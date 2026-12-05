package ie.cataphract.shared

import java.io.Reader
import java.io.Writer

/** The CSV is authoritative. Produce the same field names and scalar types as the legacy watch JSON. */
object MetricsProjection {
    const val HEADER="timestamp_utc,metric,value,unit,interval_start_utc,zone_id,source"
    private val keys=HEADER.split(',')
    private fun quote(s:String):String=buildString{
        append('"')
        for(c in s)when(c){
            '"'->append("\\\"")
            '\\'->append("\\\\")
            '\n'->append("\\n")
            '\r'->append("\\r")
            '\t'->append("\\t")
            else->if(c.code<32){append("\\u");append(c.code.toString(16).padStart(4,'0'))}else append(c)
        }
        append('"')
    }
    private val quotedKeys=keys.map{quote(it)+":"}
    fun writeJson(input:Reader,output:Writer):Int{
        val reader=input.buffered()
        require(reader.readLine()==HEADER){"Unexpected metrics header"}
        output.write("[\n")
        var count=0
        while(true){
            val line=reader.readLine()?:break
            if(line.isBlank())continue
            val row=line.split(',')
            require(row.size==keys.size){"Malformed metric row"}
            if(count>0)output.write(",\n")
            val b=StringBuilder(256).append('{')
            row.forEachIndexed{i,v->
                if(i>0)b.append(',')
                b.append(quotedKeys[i])
                val number=if(i==2)v.toDoubleOrNull()?.takeIf{it.isFinite()}else null
                b.append(if(v.isEmpty())"null" else if(number!=null)number.toString() else quote(v))
            }
            output.write(b.append('}').toString());count++
        }
        output.write("\n]\n");output.flush()
        return count
    }
}
