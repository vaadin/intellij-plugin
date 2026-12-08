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
 * The public way to ask the platform, `RunContentManager.getAllDescriptors()`, reads the run tool windows' content.
 * Toolbar updates that called it on the EDT were slow enough to be reported as freezes (#571).
 */
@Service(Service.Level.PROJECT)
class RunningConfigurationsService {

    private val running = ConcurrentHashMap<ProcessHandler, RunnerAndConfigurationSettings>()

    /**
     * Whether a process started from [settings], with any executor, is still running. Settings are compared by
     * identity, so a configuration renamed while it runs still counts as running.
     */
    fun isRunning(settings: RunnerAndConfigurationSettings): Boolean =
        running.any { (handler, started) -> started === settings && !handler.isProcessTerminated }

    /** Feeds [RunningConfigurationsService] from the project's execution events. */
    class Listener(private val project: Project) : ExecutionListener {

        override fun processStarted(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler) {
            val settings = env.runnerAndConfigurationSettings ?: return
            val running = project.service<RunningConfigurationsService>().running
            // termination is not always reported; drop those entries so they don't pile up
            running.keys.removeIf { it.isProcessTerminated }
            running[handler] = settings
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
