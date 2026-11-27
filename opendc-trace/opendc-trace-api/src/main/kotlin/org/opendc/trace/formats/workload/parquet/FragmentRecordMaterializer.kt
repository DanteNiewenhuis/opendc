/*
 * Copyright (c) 2022 AtLarge Research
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

package org.opendc.trace.formats.workload.parquet

import org.apache.parquet.io.api.Converter
import org.apache.parquet.io.api.GroupConverter
import org.apache.parquet.io.api.PrimitiveConverter
import org.apache.parquet.io.api.RecordMaterializer
import org.apache.parquet.schema.MessageType
import org.apache.parquet.schema.Type
import java.time.Duration
import java.time.Instant

/**
 * A [RecordMaterializer] for [FragmentParquetSchema] records.
 */
internal class FragmentRecordMaterializer(schema: MessageType) : RecordMaterializer<FragmentParquetSchema>() {
    /**
     * State of current record being read.
     */
    private var localId = -99
    private var localTimestamp = Instant.MIN
    private var localDuration = Duration.ZERO
    private var localCpuCount = 0
    private val localCpuUsage = ArrayList<Double>()
    private var localGpuCount = 0
    private val localGpuUsage = ArrayList<Double>()

    /**
     * Root converter for the record.
     */
    private val root =
        object : GroupConverter() {
            /**
             * The converters for the columns of the schema.
             */
            private val converters =
                schema.fields.map { type ->
                    when (type.name) {
                        "id" ->
                            object : PrimitiveConverter() {
                                override fun addInt(value: Int) {
                                    localId = value
                                }
                            }
                        "timestamp", "time" ->
                            object : PrimitiveConverter() {
                                override fun addLong(value: Long) {
                                    localTimestamp = Instant.ofEpochMilli(value)
                                }
                            }
                        "duration" ->
                            object : PrimitiveConverter() {
                                override fun addLong(value: Long) {
                                    localDuration = Duration.ofMillis(value)
                                }
                            }
                        "cpu_count", "cores" ->
                            object : PrimitiveConverter() {
                                override fun addInt(value: Int) {
                                    localCpuCount = value
                                }
                            }
                        "cpu_usage", "cpuUsage" -> usageConverter(type, localCpuUsage)
                        "gpu_count", "gpuCount", "gpu_cores", "gpuCores" ->
                            object : PrimitiveConverter() {
                                override fun addInt(value: Int) {
                                    localGpuCount = value
                                }
                            }
                        "gpu_usage", "gpuUsage" -> usageConverter(type, localGpuUsage)
                        else -> error("Unknown column $type")
                    }
                }

            override fun start() {
                localId = -99
                localDuration = Duration.ZERO
                localCpuCount = 0
                localCpuUsage.clear()
                localGpuCount = 0
                localGpuUsage.clear()
            }

            override fun end() {}

            override fun getConverter(fieldIndex: Int): Converter = converters[fieldIndex]
        }

    override fun getCurrentRecord(): FragmentParquetSchema =
        FragmentParquetSchema(
            localId,
            localDuration,
            ArrayList(localCpuUsage),
            ArrayList(localGpuUsage),
        )

    override fun getRootConverter(): GroupConverter = root

    /**
     * Create the converter for a usage column, which is a list in v7 and a single value in older traces.
     */
    private fun usageConverter(
        type: Type,
        usages: MutableList<Double>,
    ): Converter = if (type.isPrimitive) ScalarUsageConverter(usages) else ListUsageConverter(usages)

    /**
     * Helper class to convert the single usage of traces older than v7 into a list with one element.
     */
    private class ScalarUsageConverter(private val usages: MutableList<Double>) : PrimitiveConverter() {
        override fun addDouble(value: Double) {
            usages.add(value)
        }
    }

    /**
     * Helper class to convert a list with the usage of each node and add its elements to [usages].
     */
    private class ListUsageConverter(private val usages: MutableList<Double>) : GroupConverter() {
        private var localUsage = 0.0

        private val elementConverter =
            object : PrimitiveConverter() {
                override fun addDouble(value: Double) {
                    localUsage = value
                }
            }

        private val listGroupConverter =
            object : GroupConverter() {
                override fun getConverter(fieldIndex: Int): Converter {
                    // fieldIndex = 0 corresponds to "element" or "item"
                    require(fieldIndex == 0)
                    return elementConverter
                }

                override fun start() {
                    localUsage = 0.0
                }

                // The element is added here, so that a null element does not shift the usage of the nodes after it
                override fun end() {
                    usages.add(localUsage)
                }
            }

        override fun getConverter(fieldIndex: Int): Converter {
            // fieldIndex = 0 corresponds to "list"
            require(fieldIndex == 0)
            return listGroupConverter
        }

        override fun start() {}

        override fun end() {}
    }
}
