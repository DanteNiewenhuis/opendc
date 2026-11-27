/*
 * Copyright (c) 2024 AtLarge Research
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package org.opendc.trace.parquet.exporter

import org.apache.hadoop.conf.Configuration
import org.apache.parquet.hadoop.api.WriteSupport
import org.apache.parquet.io.api.Binary
import org.apache.parquet.io.api.RecordConsumer
import org.apache.parquet.schema.MessageType
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName.BINARY
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName.BOOLEAN
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName.DOUBLE
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName.FLOAT
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName.INT32
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName.INT64
import org.apache.parquet.schema.Type
import org.apache.parquet.schema.Types
import org.opendc.trace.parquet.ParquetDataWriter
import java.io.File

public class Exporter<T : Exportable>
    @PublishedApi
    internal constructor(
        outputFile: File,
        writeSupp: () -> WriteSupport<T>,
        bufferSize: Int,
        writerThreads: Int,
        shardKey: ((T) -> Int)?,
    ) : ParquetDataWriter<T>(
            path = outputFile,
            writeSupport = writeSupp,
            bufferSize = bufferSize,
            writerThreads = writerThreads,
            shardKey = shardKey,
        ) {
        public companion object {
            /**
             * Reified constructor that allows to use the runtime [Class.getSimpleName] name of [T] as the schema name.
             * @param[outputFile]   the output file where the [Exportable]s will be written.
             * @param[columns]       the columns that will be included in the output parquet file.
             * @param[schemaName]   the name of the schema of the output parquet file.
             * @param[bufferSize]   the maximum number of records waiting to be written.
             * @param[writerThreads] the number of threads that write the records.
             * @param[shardKey]     the key of a record that determines its writer thread, so that the records with the
             * same key are written in order, or `null` to hand the records to the threads in batches in turn.
             */
            public inline operator fun <reified T : Exportable> invoke(
                outputFile: File,
                vararg columns: ExportColumn<T> = emptyArray(),
                schemaName: String? = null,
                bufferSize: Int = 4096,
                writerThreads: Int = 1,
                noinline shardKey: ((T) -> Int)? = null,
            ): Exporter<T> {
                val columnSet = checkColumns(columns.toSet())
                val name = schemaName ?: T::class.simpleName ?: "unknown"
                return Exporter(
                    outputFile = outputFile,
                    writeSupp = { writeSuppFor(columnSet, schemaName = name) },
                    bufferSize = bufferSize,
                    writerThreads = writerThreads,
                    shardKey = shardKey,
                )
            }

            /**
             * Reified constructor that allows to use the runtime [Class.getSimpleName] name of [T] as the schema name.
             * @param[outputFile]   the output file where the [Exportable]s will be written.
             * @param[columns]       the columns that will be included in the output parquet file.
             * @param[schemaName]   the name of the schema of the output parquet file.
             * @param[bufferSize]   the maximum number of records waiting to be written.
             * @param[writerThreads] the number of threads that write the records.
             * @param[shardKey]     the key of a record that determines its writer thread, so that the records with the
             * same key are written in order, or `null` to hand the records to the threads in batches in turn.
             */
            public inline operator fun <reified T : Exportable> invoke(
                outputFile: File,
                columns: Collection<ExportColumn<T>> = emptySet(),
                schemaName: String? = null,
                bufferSize: Int = 4096,
                writerThreads: Int = 1,
                noinline shardKey: ((T) -> Int)? = null,
            ): Exporter<T> {
                val columnSet = checkColumns(columns.toSet())
                val name = schemaName ?: T::class.simpleName ?: "unknown"
                return Exporter(
                    outputFile = outputFile,
                    writeSupp = { writeSuppFor(columnSet, schemaName = name) },
                    bufferSize = bufferSize,
                    writerThreads = writerThreads,
                    shardKey = shardKey,
                )
            }

            /**
             * Check that the exporter can write [columns], when it is created rather than when its writer threads start.
             *
             * @return [columns].
             */
            @PublishedApi
            internal fun <T : Exportable> checkColumns(columns: Set<ExportColumn<T>>): Set<ExportColumn<T>> {
                for (column in columns) {
                    require(!column.isList || isPrimitiveList(column.field)) {
                        "List column ${column.name} must have the three-level LIST structure with a primitive element"
                    }
                    require(column.primitiveTypeName in SUPPORTED_TYPES) {
                        "Parquet primitive type '${column.primitiveTypeName}' of column ${column.name} is not supported"
                    }
                }
                return columns
            }

            /**
             * Whether [field] is a LIST group whose single repeated group holds a single primitive element.
             */
            private fun isPrimitiveList(field: Type): Boolean {
                val list = field.asGroupType()
                if (list.fieldCount != 1 || list.getType(0).isPrimitive || !list.getType(0).isRepetition(Type.Repetition.REPEATED)) {
                    return false
                }
                val repeated = list.getType(0).asGroupType()
                return repeated.fieldCount == 1 && repeated.getType(0).isPrimitive
            }

            /**
             * @return an anonymous [WriteSupport] for [T] with only the columns included in [columns].
             */
            @PublishedApi
            internal fun <T : Exportable> writeSuppFor(
                columns: Set<ExportColumn<T>>,
                schemaName: String,
            ): WriteSupport<T> =
                object : WriteSupport<T>() {
                    private lateinit var cons: RecordConsumer

                    private val schema: MessageType =
                        Types
                            .buildMessage()
                            .addFields(*columns.map { it.field }.toTypedArray())
                            .named(schemaName)

                    /**
                     * The columns in schema order, with what is needed to write their values looked up once.
                     */
                    private val writers = columns.mapIndexed { index, column -> ColumnWriter(column, index) }.toTypedArray()

                    override fun init(configuration: Configuration): WriteContext = WriteContext(schema, emptyMap())

                    override fun prepareForWrite(recordConsumer: RecordConsumer) {
                        cons = recordConsumer
                    }

                    override fun write(record: T) {
                        val cons = cons
                        cons.startMessage()

                        for (writer in writers) {
                            val value = writer.getValue(record)
                            if (value == null) {
                                check(writer.isOptional) { "trying to insert null value in required column ${writer.name}" }
                                continue
                            }

                            cons.startField(writer.name, writer.index)
                            if (writer.isList) {
                                writeList(cons, writer, value as List<*>)
                            } else {
                                writeValue(cons, writer.type, value)
                            }
                            cons.endField(writer.name, writer.index)
                        }

                        cons.endMessage()
                    }
                }
        }
    }

/**
 * Write [value] as a value of [type]. Numbers are converted, e.g. a Double to the Float of a FLOAT column.
 */
private fun writeValue(
    cons: RecordConsumer,
    type: PrimitiveTypeName,
    value: Any,
) {
    when (type) {
        INT32 -> cons.addInteger((value as Number).toInt())
        INT64 -> cons.addLong((value as Number).toLong())
        FLOAT -> cons.addFloat((value as Number).toFloat())
        DOUBLE -> cons.addDouble((value as Number).toDouble())
        BINARY -> cons.addBinary(value as Binary)
        BOOLEAN -> cons.addBoolean(value as Boolean)
        else -> error("Parquet primitive type '$type' is not supported")
    }
}

/**
 * Write [values] as the content of the list column of [writer]: its repeated group, with one element in each repetition.
 * An empty list has no repetitions.
 */
private fun writeList(
    cons: RecordConsumer,
    writer: ColumnWriter<*>,
    values: List<*>,
) {
    cons.startGroup()
    if (values.isNotEmpty()) {
        cons.startField(writer.repeatedName, 0)
        for (value in values) {
            cons.startGroup()
            if (value == null) {
                check(writer.isElementOptional) { "trying to insert null element in list column ${writer.name}" }
            } else {
                cons.startField(writer.elementName, 0)
                writeValue(cons, writer.type, value)
                cons.endField(writer.elementName, 0)
            }
            cons.endGroup()
        }
        cons.endField(writer.repeatedName, 0)
    }
    cons.endGroup()
}

/**
 * A column of an [Exporter], with what is needed to write one of its values looked up once rather than per value.
 *
 * @param index The index of the column in the schema.
 */
private class ColumnWriter<T : Exportable>(column: ExportColumn<T>, val index: Int) {
    val name: String = column.name
    val type: PrimitiveTypeName = column.primitiveTypeName
    val isOptional: Boolean = column.field.isRepetition(Type.Repetition.OPTIONAL)
    val getValue: (T) -> Any? = column.getValue

    // For a list column: the names of its repeated group and of the element in it, and whether an element can be null
    val isList: Boolean = column.isList
    val repeatedName: String = if (isList) column.field.asGroupType().getType(0).name else ""
    val elementName: String = column.valueField.name
    val isElementOptional: Boolean = column.valueField.isRepetition(Type.Repetition.OPTIONAL)
}

/**
 * The Parquet primitive types the [Exporter] can write.
 */
private val SUPPORTED_TYPES = setOf(INT32, INT64, FLOAT, DOUBLE, BINARY, BOOLEAN)
