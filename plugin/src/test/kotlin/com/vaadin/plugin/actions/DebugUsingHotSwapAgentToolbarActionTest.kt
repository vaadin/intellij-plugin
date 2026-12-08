package com.vaadin.plugin.actions

import com.intellij.execution.ExecutionListener
import com.intellij.execution.ExecutionManager
import com.intellij.execution.ExecutorRegistry
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.application.ApplicationConfigurationType
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.process.NopProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.vaadin.plugin.hotswapagent.HotswapAgentExecutor

class DebugUsingHotSwapAgentToolbarActionTest : BasePlatformTestCase() {

    private val action = DebugUsingHotSwapAgentToolbarAction()

    private lateinit var selected: RunnerAndConfigurationSettings

    override fun setUp() {
        super.setUp()
        val runManager = RunManager.getInstance(project)
        selected = runManager.createConfiguration("App", ApplicationConfigurationType::class.java)
        runManager.addConfiguration(selected)
        runManager.selectedConfiguration = selected
    }

    override fun tearDown() {
        try {
            RunManager.getInstance(project).removeConfiguration(selected)
        } finally {
            super.tearDown()
        }
    }

    fun testUpdatesOnBackgroundThread() {
        assertEquals(ActionUpdateThread.BGT, action.actionUpdateThread)
    }

    fun testOffersRerunOnlyWhileSelectedConfigurationRuns() {
        assertEquals("Debug using HotSwapAgent", updatedText())

        val handler = NopProcessHandler()
        publisher().processStarted(HotswapAgentExecutor.ID, environment(selected), handler)
        assertEquals("Rerun using HotSwapAgent", updatedText())

        handler.destroyProcess()
        publisher().processTerminated(HotswapAgentExecutor.ID, environment(selected), handler, 0)
        assertEquals("Debug using HotSwapAgent", updatedText())
    }

    fun testIgnoresOtherRunningConfiguration() {
        val other =
            RunManager.getInstance(project).createConfiguration("Other", ApplicationConfigurationType::class.java)
        publisher().processStarted(HotswapAgentExecutor.ID, environment(other), NopProcessHandler())

        assertEquals("Debug using HotSwapAgent", updatedText())
    }

    private fun updatedText(): String? {
        val event = TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project))
        action.update(event)
        assertTrue(event.presentation.isEnabledAndVisible)
        return event.presentation.text
    }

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
}
