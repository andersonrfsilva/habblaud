package br.com.xlinx.habblaud

import android.content.Context
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveCallServiceInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun staleStartDoesNotCrashTheApp() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Sem LiveCall corrente nem pedido pendente: o serviço precisa entrar em primeiro plano antes de parar.
            context.startForegroundService(
                Intent(context, LiveCallService::class.java).setAction("start").putExtra("call", "obsoleto"),
            )
            Thread.sleep(3_000)
            assertTrue(scenario.state.isAtLeast(Lifecycle.State.STARTED))
        }
    }
}
