private fun sendSocketHello(host: String, port: Int, payload: String) {
        setStatus("Connecting...")
        addLog("Socket -> $host:$port")
        ioScope.launch {
            var socket: Socket? = null
            try {
                socket = Socket()
                socket.soTimeout = 0
                socket.connect(InetSocketAddress(host, port), 4000)

                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

                writer.write(payload)
                writer.newLine()
                writer.write("OS=Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                writer.newLine()
                writer.flush()

                withContext(Dispatchers.Main) {
                    setStatus("Connected (Listening)")
                    addLog("Sent HELLO & OS")
                }

                while (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == true && !socket.isClosed) {
                    val line = reader.readLine() ?: break
                    val cmd = line.trim()
                    if (cmd.isEmpty()) continue

                    withContext(Dispatchers.Main) {
                        addLog("Cmd: $cmd")
                        when {
                            cmd.equals("PING", ignoreCase = true) -> {
                                ioScope.launch {
                                    try {
                                        writer.write("PONG")
                                        writer.newLine()
                                        writer.flush()
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                            cmd.equals("START_REC", ignoreCase = true) -> {
                                requestMicAndRecord()
                            }
                            cmd.equals("STOP_REC", ignoreCase = true) -> {
                                stopRecording()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    setStatus("Disconnected")
                    addLog("Socket closed: ${e.message ?: "EOF"}")
                }
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                withContext(Dispatchers.Main) {
                    setStatus("Disconnected")
                }
            }
        }
    }
