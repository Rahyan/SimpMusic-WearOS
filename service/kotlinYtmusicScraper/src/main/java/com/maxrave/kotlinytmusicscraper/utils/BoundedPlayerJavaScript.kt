package com.maxrave.kotlinytmusicscraper.utils

import com.eclipsesource.v8.V8
import com.liskovsoft.googlecommon.common.js.BoundedV8Execution
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** NewPipe's default Rhino runner has no execution deadline. Keep its extracted functions bounded. */
internal object BoundedPlayerJavaScript {
    fun run(code: String, function: String, parameters: Array<out String>): String {
        require(code.length <= 5_000_000 && function.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*")))
        BlockingExtraction.ensureActive()
        val vm = V8.createV8Runtime()
        val deadline = BoundedV8Execution(vm, 5_000)
        val cancellation = BlockingExtraction.onCancel(deadline::cancel)
        try {
            vm.executeVoidScript(code)
            val result = vm.executeStringScript("$function.apply(this,${Json.encodeToString(parameters.toList())})")
            BlockingExtraction.ensureActive()
            if (deadline.isExpired) throw java.net.SocketTimeoutException("Player JavaScript deadline exceeded")
            return result
        } finally {
            cancellation.close(); deadline.close(); vm.release(false)
        }
    }
}
