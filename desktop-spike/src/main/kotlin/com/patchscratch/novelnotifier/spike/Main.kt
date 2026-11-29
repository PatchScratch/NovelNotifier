package com.patchscratch.novelnotifier.spike

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.delay
import org.jetbrains.skia.ImageInfo
import kotlinx.coroutines.launch

/** The spike's window. `--auto` runs everything, writes `run/results.txt`, and can exit. */
fun main(args: Array<String>) = application {
    val options = Options.parse(args.toList())
    val spike = Spike(options)
    // An exception on the AWT thread would otherwise vanish into the console without a trace:
    // AWT prints them without one.
    Thread.setDefaultUncaughtExceptionHandler { thread, error -> spike.log.add("UNCAUGHT on ${thread.name}: $error") }
    java.awt.Toolkit.getDefaultToolkit().systemEventQueue.push(object : java.awt.EventQueue() {
        override fun dispatchEvent(event: java.awt.AWTEvent) {
            try {
                super.dispatchEvent(event)
            } catch (error: Throwable) {
                spike.log.add("AWT thread threw $error")
                error.stackTrace.take(8).forEach { spike.log.add("      at $it") }
            }
        }
    })
    Window(
        onCloseRequest = {
            spike.exit()
            exitApplication()
        },
        title = "desktop-spike: Chromium inside Compose",
        state = rememberWindowState(size = DpSize(1320.dp, 920.dp)),
    ) {
        MaterialTheme(colorScheme = lightColorScheme()) { SpikeUi(spike, onExit = { spike.exit(); exitApplication() }) }
    }
}

@Composable
fun SpikeUi(spike: Spike, onExit: () -> Unit) {
    val options = spike.options
    val scope = rememberCoroutineScope()
    val log by spike.log.lines.collectAsState()
    val mode by spike.mode.collectAsState()
    val overlay by spike.overlay.collectAsState()
    val results by spike.results.collectAsState()
    val busy by spike.busy.collectAsState()
    val ready by spike.ready.collectAsState()
    var menuOpen by remember { mutableStateOf(false) }

    // `--auto` runs the list once and exits when told to. Otherwise Chromium is only started.
    LaunchedEffect(Unit) {
        if (options.auto) {
            spike.runAll {
                if (options.exitAfterSeconds > 0) delay(options.exitAfterSeconds * 1000)
                onExit()
            }
        } else {
            runCatching { spike.ensureStarted() }.onFailure { spike.result("Chromium did not start: $it") }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.weight(1f)) {
            Column(Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(8.dp)) {
                Text("Rendering", style = MaterialTheme.typography.titleSmall)
                Mode.entries.forEach { m ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = mode == m, onClick = { spike.mode.value = m }, enabled = ready)
                        Text(m.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 4.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = overlay, onCheckedChange = { spike.overlay.value = it })
                    Text("A Compose overlay on top of the browser", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 8.dp))
                }

                Spacer(Modifier.height(8.dp))
                Text("Experiments", style = MaterialTheme.typography.titleSmall)
                ExperimentButton("Scrape surface", busy, spike) { it.scrapeSurface() }
                ExperimentButton("Off-screen input", busy, spike) { it.offscreenInput() }
                ExperimentButton("Navigator host", busy, spike) { it.navigatorHost() }
                ExperimentButton("Memory, six tabs", busy, spike) { it.memory() }
                ExperimentButton("Echo page in this view", busy, spike) { it.echoInView() }
                ExperimentButton("Load Novel Updates once", busy || spike.cloudflareLoads > 0, spike) { it.cloudflareOnce() }

                Spacer(Modifier.height(8.dp))
                Text("Results  (also written to run/results.txt)", style = MaterialTheme.typography.titleSmall)
                LazyColumn(Modifier.fillMaxWidth().height(330.dp)) {
                    items(results) { line -> Text(line, style = MaterialTheme.typography.bodySmall) }
                }
            }

            // A vertical one: a HorizontalDivider fills all the width a Row offers, and
            // leaves the browser area with none.
            VerticalDivider()
            Box(Modifier.weight(1f).fillMaxHeight().border(1.dp, Color.Gray)) {
                key(mode) {
                    if (ready) {
                        // JCEF's own component, placed in the Compose window.
                        if (mode == Mode.AWT_TEST) {
                            SwingPanel(
                                factory = {
                                    java.awt.Panel().apply {
                                        layout = java.awt.BorderLayout()
                                        background = java.awt.Color(0xFFEEDDAA.toInt())
                                        add(javax.swing.JLabel("A JLabel: light, painted by Swing", javax.swing.SwingConstants.CENTER), java.awt.BorderLayout.NORTH)
                                        add(object : java.awt.Canvas() {
                                            override fun paint(g: java.awt.Graphics) {
                                                g.color = java.awt.Color(0x3366CC); g.fillRect(0, 0, width, height)
                                                g.color = java.awt.Color.WHITE; g.drawString("A java.awt.Canvas: heavy, a native window", 20, 40)
                                            }
                                        }, java.awt.BorderLayout.CENTER)
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else if (mode == Mode.OSR_COMPOSE) {
                            ComposePaintedBrowser(spike.composePainted)
                        } else {
                            SwingPanel(factory = { spike.tab(mode).uiComponent }, modifier = Modifier.fillMaxSize())
                        }
                    } else {
                        Text("Starting Chromium…", Modifier.align(Alignment.Center))
                    }
                }
                if (overlay) {
                    Box(
                        Modifier.align(Alignment.TopCenter).fillMaxWidth().height(110.dp)
                            .background(Color(0xCCEE1744))
                            .padding(8.dp)
                    ) {
                        Text(
                            "A Compose overlay, 110 dp tall, over the top of the browser.\n" +
                                "If you can read this over page content, Compose draws above the browser.",
                            color = Color.White,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
            }
        }

        HorizontalDivider()
        Column(Modifier.fillMaxWidth().background(Color(0xFFE8ECF2)).padding(horizontal = 8.dp, vertical = 4.dp)) {
            if (ready) {
                val tab = spike.tab(mode)
                val address by tab.address.collectAsState()
                val title by tab.title.collectAsState()
                val loading by tab.loading.collectAsState()
                val pageEvents by spike.engine.pageEvents.collectAsState()
                Text("Mode ${mode.name.lowercase()}: ${if (loading) "loading " else ""}$address  «$title»", style = MaterialTheme.typography.bodySmall)
                Text("Page events: " + pageEvents.takeLast(4).joinToString("   |   "), style = MaterialTheme.typography.bodySmall)
            } else {
                Text("Chromium is starting; the first run unpacks about 100 MB.", style = MaterialTheme.typography.bodySmall)
            }
        }
        LazyColumn(Modifier.fillMaxWidth().height(250.dp).background(Color(0xFF12161B)).padding(8.dp)) {
            items(log.reversed()) { line ->
                Text(line, color = Color(0xFFD4DCE4), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        }
    }
}

/**
 * Chromium's frames drawn by Compose itself. None of JCEF's is on screen: its component only
 * exists, sized, so that JCEF knows what to paint. What Compose draws over it stays on top.
 */
@Composable
private fun ComposePaintedBrowser(tab: Engine.Tab) {
    val frames by tab.frames.collectAsState()
    var size by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(size) {
        if (size != IntSize.Zero) tab.sizeUnshown(size.width, size.height)
    }
    // Chromium's frame is BGRA, the layout of a Skia bitmap here, so it is copied in as it is.
    val skia = remember(tab) { org.jetbrains.skia.Bitmap() }
    val image = remember(frames) {
        tab.lastFrame?.let { frame ->
            val info = ImageInfo.makeN32Premul(frame.width, frame.height)
            if (skia.width != frame.width || skia.height != frame.height) skia.allocPixels(info)
            skia.installPixels(info, frame.bytes, frame.width * 4)
            skia.asComposeImageBitmap()
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { size = it }.background(Color.White)) {
        image?.let { Image(bitmap = it, contentDescription = null, contentScale = ContentScale.None, modifier = Modifier.fillMaxSize()) }
            ?: Text("Waiting for a frame…", Modifier.align(Alignment.Center))
    }
}

@Composable
private fun ExperimentButton(label: String, disabled: Boolean, spike: Spike, run: suspend (Spike) -> Unit) {
    val scope = rememberCoroutineScope()
    val ready by spike.ready.collectAsState()
    OutlinedButton(
        onClick = { scope.launch { spike.busy.value = true; try { run(spike) } finally { spike.busy.value = false } } },
        enabled = !disabled && ready,
        modifier = Modifier.padding(vertical = 2.dp),
    ) { Text(label) }
}
