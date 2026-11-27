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

import org.apache.hadoop.conf.Configuration
import org.apache.parquet.hadoop.api.WriteSupport
import org.apache.parquet.io.api.RecordConsumer

/**
 * Support for writing [FragmentParquetSchema] instances to Parquet format.
 */
internal class FragmentWriteSupport : WriteSupport<FragmentParquetSchema>() {
    /**
     * The current active record consumer.
     */
    private lateinit var recordConsumer: RecordConsumer

    override fun init(configuration: Configuration): WriteContext {
        return WriteContext(FRAGMENT_SCHEMA, emptyMap())
    }

    override fun prepareForWrite(recordConsumer: RecordConsumer) {
        this.recordConsumer = recordConsumer
    }

    override fun write(record: FragmentParquetSchema) {
        write(recordConsumer, record)
    }

    private fun write(
        consumer: RecordConsumer,
        record: FragmentParquetSchema,
    ) {
        consumer.startMessage()

        consumer.startField("id", 0)
        consumer.addInteger(record.id)
        consumer.endField("id", 0)

        consumer.startField("duration", 1)
        consumer.addLong(record.duration.toMillis())
        consumer.endField("duration", 1)

        writeUsage(consumer, "cpu_usage", 2, record.cpuUsage)
        writeUsage(consumer, "gpu_usage", 3, record.gpuUsage)

        consumer.endMessage()
    }

    /**
     * Write the usage of each node as a list. An empty list is omitted, since Parquet does not allow empty fields.
     */
    private fun writeUsage(
        consumer: RecordConsumer,
        name: String,
        index: Int,
        usages: List<Double>,
    ) {
        if (usages.isEmpty()) {
            return
        }

        consumer.startField(name, index)
        consumer.startGroup()
        consumer.startField("list", 0)

        for (usage in usages) {
            consumer.startGroup()
            consumer.startField("element", 0)
            consumer.addDouble(usage)
            consumer.endField("element", 0)
            consumer.endGroup()
        }

        consumer.endField("list", 0)
        consumer.endGroup()
        consumer.endField(name, index)
    }
}
