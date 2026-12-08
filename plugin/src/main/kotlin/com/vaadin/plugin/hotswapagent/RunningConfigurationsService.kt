package com.vaadin.plugin.hotswapagent

import com.intellij.execution.ExecutionListener
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import java.util.concurrent.ConcurrentHashMap

/**
 * Knows which run configurations of a project have a live process, and answers from any thread.
 *
 * The public way to ask the platform, `RunContentManager.getAllDescriptors()`, walks the run tool windows and must run
 * on the EDT, which made toolbar updates slow enough to be reported as freezes.
 */
@Service(Service.Level.PROJECT)
class RunningConfigurationsService {

    private val running = ConcurrentHashMap<ProcessHandler, String>()

    /** Whether a process started from [settings], with any executor, is still running. */
    fun isRunning(settings: RunnerAndConfigurationSettings): Boolean =
        running.any { (handler, id) -> id == settings.uniqueID && !handler.isProcessTerminated }

    /** Feeds [RunningConfigurationsService] from the project's execution events. */
    class Listener(private val project: Project) : ExecutionListener {

        override fun processStarted(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler) {
            val settings = env.runnerAndConfigurationSettings ?: return
            project.service<RunningConfigurationsService>().running[handler] = settings.uniqueID
        }

        override fun processTerminated(
            executorId: String,
            env: ExecutionEnvironment,
            handler: ProcessHandler,
            exitCode: Int
        ) {
            project.service<RunningConfigurationsService>().running.remove(handler)
        }
    }
}
