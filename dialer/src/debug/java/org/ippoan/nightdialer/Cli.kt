package org.ippoan.nightdialer

import org.ippoan.nightdial.DialClient

/** 通し試験用。app_process で動かし、同じ端末の発信係に頼む。配布する release には入らない。 */
object Cli {
    @JvmStatic
    fun main(args: Array<String>) {
        println(DialClient(args[0]).dial("127.0.0.1", args[1]))
    }
}
