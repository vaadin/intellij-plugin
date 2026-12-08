package com.vaadin.plugin.actions

import com.intellij.execution.ExecutionListener
import com.intellij.execution.ExecutionManager
import com.intellij.execution.ExecutorRegistry
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.application.ApplicationConfigurationType
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.jar.JarApplicationConfigurationType
import com.intellij.execution.process.NopProcessHandler
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.vaadin.plugin.hotswapagent.HotswapAgentExecutor
import java.util.concurrent.Callable

class DebugUsingHotSwapAgentToolbarActionTest : BasePlatformTestCase() {

    private val action = DebugUsingHotSwapAgentToolbarAction()

    private lateinit var selected: RunnerAndConfigurationSettings

    private val started = mutableListOf<Pair<RunnerAndConfigurationSettings, ProcessHandler>>()

    override fun setUp() {
        super.setUp()
        val runManager = RunManager.getInstance(project)
        selected = runManager.createConfiguration("App", ApplicationConfigurationType::class.java)
        runManager.addConfiguration(selected)
        runManager.selectedConfiguration = selected
    }

    /** The light project, and so its running-configurations service, is shared with the next test. */
    override fun tearDown() {
        try {
            started.forEach { (settings, handler) ->
                handler.destroyProcess()
                terminate(settings, handler)
            }
            RunManager.getInstance(project).removeConfiguration(selected)
        } finally {
            super.tearDown()
        }
    }

    fun testUpdatesOnBackgroundThread() {
        assertEquals(ActionUpdateThread.BGT, action.actionUpdateThread)
    }

    fun testOffersRerunWhileSelectedConfigurationRuns() {
        assertEquals(DEBUG, updatedText())

        start(selected)

        assertEquals(RERUN, updatedText())
    }

    fun testOffersRerunWhenRunningConfigurationIsRenamed() {
        start(selected)

        selected.name = "Renamed"

        assertEquals(RERUN, updatedText())
    }

    fun testOffersDebugAgainWhenTerminationIsReported() {
        val handler = start(selected)

        terminate(selected, handler)

        assertEquals(DEBUG, updatedText())
    }

    fun testOffersDebugAgainWhenProcessEndsUnreported() {
        val handler = start(selected)

        handler.destroyProcess()

        assertEquals(DEBUG, updatedText())
    }

    fun testIgnoresOtherConfigurationWithSameName() {
        start(RunManager.getInstance(project).createConfiguration("App", JarApplicationConfigurationType::class.java))

        assertEquals(DEBUG, updatedText())
    }

    private fun start(settings: RunnerAndConfigurationSettings): ProcessHandler {
        val handler = NopProcessHandler().apply { startNotify() }
        started += settings to handler
        publisher().processStarted(HotswapAgentExecutor.ID, environment(settings), handler)
        return handler
    }

    private fun terminate(settings: RunnerAndConfigurationSettings, handler: ProcessHandler) {
        publisher().processTerminated(HotswapAgentExecutor.ID, environment(settings), handler, 0)
    }

    /** Updates the action on a pooled thread, as the platform does for a BGT action. */
    private fun updatedText(): String? =
        ApplicationManager.getApplication()
            .executeOnPooledThread(
                Callable {
                    val event = TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project))
                    action.update(event)
                    assertTrue(event.presentation.isEnabledAndVisible)
                    event.presentation.text
                })
            .get()

    private fun publisher(): ExecutionListener = project.messageBus.syncPublisher(ExecutionManager.EXECUTION_TOPIC)

    private fun environment(settings: RunnerAndConfigurationSettings): ExecutionEnvironment {
        val executor = ExecutorRegistry.getInstance().getExecutorById(HotswapAgentExecutor.ID)!!
        return ExecutionEnvironment(executor, NoopRunner, settings, project)
    }

    private object NoopRunner : ProgramRunner<RunnerSettings> {
        override fun getRunnerId(): String = "Vaadin.TestNoopRunner"

        override fun canRun(executorId: String, profile: RunProfile): Boolean = false

        override fun execute(environment: ExecutionEnvironment) = Unit
    }

    private companion object {
        const val DEBUG = "Debug using HotSwapAgent"
        const val RERUN = "Rerun using HotSwapAgent"
    }
}
