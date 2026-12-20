@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.cli

import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.awt.EventQueue

internal class CliControl(private val warn: (String) -> Unit) : AutoCloseable {
    private val log = System.getLogger(javaClass.name)
    private var session: Session? = null

    fun configure(enabled: Boolean) {
        if (!enabled) return close()
        if (session != null) return
        try {
            session = Session()
        } catch (error: Exception) {
            unavailable(error)
        } catch (error: LinkageError) {
            unavailable(error)
        }
    }

    private fun unavailable(error: Throwable) {
        log.log(System.Logger.Level.WARNING, "无法启动命令行控制", error)
        warn("无法启动命令行控制，请检查是否有其他椒盐实例已开启此功能，或查看椒盐日志。")
    }

    override fun close() {
        session?.close()
        session = null
    }

    private inner class Session : AutoCloseable {
        private val commands = PlaybackCommands()
        private val pipe = CommandPipe()
        private val worker = Thread.ofPlatform().daemon().name("Salt Enhancement CLI").unstarted {
            try {
                pipe.serve(::dispatch)
            } catch (error: Exception) {
                failed(error)
            } catch (error: LinkageError) {
                failed(error)
            } finally {
                pipe.close()
            }
        }
        @Volatile private var closed = false

        init {
            worker.start()
        }

        private fun failed(error: Throwable) {
            log.log(System.Logger.Level.WARNING, "命令行控制已停止", error)
            EventQueue.invokeLater {
                if (!closed) warn("命令行控制已停止，请重新开启此选项。")
            }
        }

        private fun dispatch(request: String): String {
            try {
                val result = runBlocking(Dispatchers.IO) {
                    withTimeout(3500) { commands.execute(request) }
                }
                return "0 $result"
            } catch (_: TimeoutCancellationException) {
                return "1 操作超时，请检查播放状态后再决定是否重试。"
            } catch (_: InterruptedException) {
                return "1 命令行控制已停止。"
            } catch (_: CancellationException) {
                return "1 操作已取消。"
            } catch (error: CliFailure) {
                return "${error.code} ${error.message}"
            } catch (_: PluginPermissionDeniedException) {
                return "1 请授予 Salt Enhancement「允许读取曲库」权限。"
            } catch (error: Exception) {
                log.log(System.Logger.Level.WARNING, "无法执行命令", error)
            } catch (error: LinkageError) {
                log.log(System.Logger.Level.WARNING, "无法执行命令", error)
            }
            return "1 操作失败，请检查椒盐日志。"
        }

        override fun close() {
            closed = true
            pipe.stop()
            // Cancel pending main-thread work before waiting. SPW can stop plugins on that thread.
            worker.interrupt()
            worker.join()
        }
    }
}

internal class CliFailure(message: String, val code: Int = 1) : Exception(message)
internal fun invalid(message: String = "参数错误，请运行 spw --help。"): Nothing = throw CliFailure(message, 2)
