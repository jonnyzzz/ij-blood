package com.jonnyzzz.blood.hexana

import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.jonnyzzz.blood.run.Debugging
import com.jonnyzzz.blood.run.SourceRunConfiguration
import org.jetbrains.hexana.debugger.api.NativeDebugProvider
import org.jetbrains.hexana.debugger.api.NativeDebugTarget

/** Debugs with Hexana, if the user has it. Nothing outside of this package may use Hexana's classes. */
class HexanaDebug : NativeDebugProvider {
    override fun isApplicable(profile: RunProfile): Boolean = Debugging.canDebug(profile)

    override fun canPutLineBreakpoint(file: VirtualFile, line: Int, project: Project): Boolean = Debugging.canStopIn(file, line)

    override fun prepareTarget(environment: ExecutionEnvironment): NativeDebugTarget {
        val indicator = ProgressManager.getInstance().progressIndicator ?: EmptyProgressIndicator()
        return NativeDebugTarget.LocalProgram(Debugging.build(environment.runProfile as SourceRunConfiguration, indicator), Debugging.TRAPS)
    }
}
