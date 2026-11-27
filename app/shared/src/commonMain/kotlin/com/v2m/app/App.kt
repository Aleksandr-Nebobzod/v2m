package com.v2m.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2m.app.resources.Res
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.ExperimentalResourceApi
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/** One transcription result (added to the version list on each run).
 *  [midiIn]/[notesIn]/[reportIn] — «Вход» (замечание 8): повторный прогон
 *  с нейтральной мелодикой, результат обработки ритмических параметров;
 *  null, когда мелодика уже нейтральна (Вход = Выход). [muted] (билд #35,
 *  п.4) — заглушенные [X]-кнопкой ноты как noteKeyOf(startTick, pitch):
 *  не звучат, из экспортов исключаются, на гистограмме — полоска; правка
 *  создаёт новую Version (откат — выбор предыдущей). */
data class Version(
    val midi: ByteArray,
    val notes: List<MidiNote>,
    val report: String,
    val wavName: String,
    val params: V2mEngine.Params,
    val midiIn: ByteArray? = null,
    val notesIn: List<MidiNote>? = null,
    val reportIn: String? = null,
    val muted: Set<Long> = emptySet(),
    val framesJson: String? = null, // сводные кадровые признаки прогона (билд #38: всегда)
    val spec: Spectrogram? = null, // спектрограмма входа: RAW (билд #47, вкладка «Спектр»)
    val specOut: Spectrogram? = null, // обработанный материал прогона (билд #50): с эффектами «Обработки»
) {
    /** Ноты «Входа» для показа: прогон «Вход» либо (он не делался) финал. */
    val notesForInput: List<MidiNote> get() = notesIn ?: notes
    val reportForInput: String get() = reportIn ?: report
}

/** Мелодическая группа движка в нейтральном состоянии? Тогда повторный
 *  прогон «Вход» не нужен — он дал бы те же ноты, что финальный. */
private fun melodyNeutral(p: V2mEngine.Params): Boolean =
    !p.useMelodiaTrick && !p.includePitchBends && p.harmonizeMerge == 0 &&
        p.minBendBins == 0 && p.globalShift == 0f && p.modeSnap == 0f &&
        p.smoothingWindow <= 1 && p.pitchMedianWindow <= 1

/** Те же параметры, но мелодика нейтральна: сдвиг/лад/слияние/колоратура
 *  выключены (не вмешиваться), мелодический проход и бенды отключены,
 *  сглаживание и стабильность питча — «выкл» (билд #54: фильтры меняют
 *  состав/границы нот, «Вход» обязан их нейтрализовать). */
private fun neutralMelody(p: V2mEngine.Params): V2mEngine.Params = p.copy(
    useMelodiaTrick = false, includePitchBends = false, harmonizeMerge = 0,
    minBendBins = 0, globalShift = 0f, modeSnap = 0f, smoothingWindow = 1,
    pitchMedianWindow = 1,
)

/** Label with long-press popup (English bold, purpose plain, examples italic). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ParamLabel(text: String, helpKey: String) {
    val h = Strings.HELP[helpKey]
    if (h == null) {
        Text(text, style = MaterialTheme.typography.body2)
        return
    }
    var open by remember { mutableStateOf(false) }
    Box {
        Text(
            text,
            style = MaterialTheme.typography.body2,
            modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { open = true }),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Column(Modifier.padding(12.dp).widthIn(max = 360.dp)) {
                Text(h.english, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.body2)
                Text(h.purpose, style = MaterialTheme.typography.body2)
                Text("например: ${h.examples}", fontStyle = FontStyle.Italic, style = MaterialTheme.typography.body2)
            }
        }
    }
}

/** Секция панели со сворачиванием. Состояние — снаружи (App.kt хранит его
 *  в prefs, билд #52 п.6 приёмки #51: «развёрнутость секций тоже следует в
 *  preferences сохранять»), поэтому [open]/[onOpenChange] — параметры, а не
 *  внутренняя память. */
@Composable
private fun Collapsible(
    title: String,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    Column {
        TextButton(onClick = { onOpenChange(!open) }, contentPadding = PaddingValues(0.dp)) {
            Text((if (open) "▾ " else "▸ ") + title, style = MaterialTheme.typography.subtitle1)
        }
        AnimatedVisibility(open) { content() }
    }
}

@Composable
@OptIn(ExperimentalMaterialApi::class) // RangeSlider (билд #46)
fun App(
    closeGuard: CloseGuard = CloseGuard(),
    // Android: запрос открытия ☰-панели из пункта ActionBar (0 — нет запроса);
    // на Android кнопка в общем экране скрыта (showMenuButton = false).
    menuRequest: Int = 0,
    showMenuButton: Boolean = true,
    // Платформенные вставки (Android: статус-бар, ActionBar, навигационная
    // полоса; OQ-A02). Поверхность Surface по-прежнему закрашивает весь экран.
    contentInsets: Modifier = Modifier,
) {
    val prefs = remember { Preferences.load() }
    var darkTheme by remember { mutableStateOf(prefs.darkTheme) } // ☰-меню «Вид»: тёмная тема
    MaterialTheme(colors = if (darkTheme) darkColors() else lightColors()) {
        var params by remember { mutableStateOf(prefs.params) }
        // Этап 4б плана Android: выбранный файл хранится содержимым и именем —
        // у выбранного документа на Android нет пути (SAF отдаёт содержимое).
        var wavBytes by remember { mutableStateOf<ByteArray?>(null) }
        var wavName by remember { mutableStateOf<String?>(null) }
        // Длительность загруженного внешнего файла (из заголовка WAV) —
        // таймер в покое, когда записи нет (замечание «б» приёмки #44)
        var wavDurSec by remember { mutableStateOf<Int?>(null) }
        // Р14 — запись с микрофона: свежая запись — текущий вход транскрипции
        // (в приоритете над выбранным файлом); [Сохранить] фиксирует копию на диск.
        var rec by remember { mutableStateOf<AudioCapture.Result?>(null) }
        var recName by remember { mutableStateOf<String?>(null) } // автоимя «rec_…wav»
        var recSaved by remember { mutableStateOf(false) }
        // Этап 4б: подтверждения — Compose-диалоги (JOptionPane недоступен вне
        // JVM). Схема асинхронная: действие продолжается колбэком после ответа.
        var askSave by remember { mutableStateOf(false) } // открыт диалог «Сохранить?»
        var askSaveNext by remember { mutableStateOf<(() -> Unit)?>(null) } // что делать после ответа
        var askOverwriteName by remember { mutableStateOf<String?>(null) } // имя в диалоге «Заменить?»
        var overwriteAnswer by remember { mutableStateOf<CompletableDeferred<Overwrite>?>(null) }
        var recPhase by remember { mutableStateOf(RecPhase.Idle) }
        var recCountdown by remember { mutableStateOf(3) } // цифра отсчёта (таймер «−0:0N»)
        var recElapsed by remember { mutableStateOf(0) } // секунды записи (таймер «m:ss», билд #40)
        var meterLevel by remember { mutableStateOf(0f) } // полоса уровня: сглаженный уровень источника
        var capture by remember { mutableStateOf<AudioCapture?>(null) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var keySel by remember { mutableStateOf(prefs.keySel) } // 0 = авто, 1..24 (см. Key.kt)
        var smoothingWindow by remember { mutableStateOf(prefs.smoothingWindow) } // нечётное 1..15 (1 = выкл); в движок — в transcribe()
        var pitchMedianWindow by remember { mutableStateOf(prefs.pitchMedianWindow) } // «Стабильность питча»: 1 = выкл, нечётные 3..7 (билд #54)
        var instrument by remember { mutableStateOf(prefs.instrument ?: (prefs.params.program + 1).coerceIn(1, 128)) } // 1..128 (GM)
        var clef by remember { mutableStateOf(prefs.clef) } // 0 = G (скрипичный), 1 = F (басовый); экспорт MusicXML
        var anacrusis by remember { mutableStateOf(prefs.anacrusis) } // затакт: неполный первый такт из N восьмых, 0..8, 0 = выкл (Р5)
        // Текст поля «Затакт» — в состоянии экрана, чтобы сбрасывать его
        // при смене входного файла вместе с anacrusis (п. «г.1» 2026-11-15)
        var anacrusisText by remember { mutableStateOf(anacrusis.toString()) }
        var listenExternal by remember { mutableStateOf(prefs.listenExternal) } // «Слушать»: false = встроенный плеер, true = внешняя программа
        // Выходная громкость MIDI (билд #51, п.2 приёмки #50: «сейчас
        // субъективно громкость миди на 20 % ниже чем WAV»): CC7 каналов
        // встроенного плеера, %; 100 — заводская громкость синтезатора
        // (замерено: CC7 = 100), запас до 127 %
        var midiVolume by remember { mutableStateOf(prefs.midiVolume) }
        // Выходная громкость WAV-воспроизведения (билд #52, п.3 приёмки #51):
        // проценты ☰-меню «Слушать», 100 = как записано; множитель — в плеер
        var wavVolume by remember { mutableStateOf(prefs.wavVolume) }
        // Развёрнутость секций панели (билд #52, п.6 приёмки #51): id → открыта;
        // секции без записи открываются по своему дефолту (см. Collapsible)
        var sections by remember { mutableStateOf(prefs.sections) }
        // Final tempo/size: export-only values (applied to the MIDI on
        // listen/save, never passed to the engine). An explicit edit
        // (override) wins, otherwise the last auto-detected value is shown
        // ("авто" before the first transcription).
        var finalTempoOverride by remember { mutableStateOf<Double?>(null) }
        // Пусто = авто (подсказка «Авто» в поле): текст редактируется как есть,
        // иначе промежуточный ввод отбрасывается и поле «залипает» (2026-11-14)
        var finalTempoText by remember { mutableStateOf("") }
        var finalTempoDetected by remember { mutableStateOf(Strings.auto) }
        var finalSizeOverride by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        var finalSizeDetected by remember { mutableStateOf(Strings.auto) }
        var lastWavDir by remember { mutableStateOf(prefs.lastWav) }
        var lastMidiDir by remember { mutableStateOf(prefs.lastMidi) }
        var lastXmlDir by remember { mutableStateOf(prefs.lastXml) }
        var versions by remember { mutableStateOf(listOf<Version>()) }
        var selected by remember { mutableStateOf(0) }
        var playing by remember { mutableStateOf(false) } // встроенный MIDI-плеер звучит (кнопка «Слушать»)
        // Воспроизведение записи (п.1 приёмки #43): ▶ справа от таймера —
        // WavPlayer; playPosSec — текущая позиция любого воспроизведения
        // (п.5: индикатор от начала + полоска канваса), -1 = ничего не играет
        var recPlaying by remember { mutableStateOf(false) }
        // ▶ во время записи: остановить захват, а прослушивание начать, когда
        // данные записи будут готовы (дефект 2026-11-14, п. «а»)
        var playAfterStop by remember { mutableStateOf(false) }
        var playPosSec by remember { mutableStateOf(-1f) }
        // «Звучание»: 0 = «Спектр» (спектрограмма входа, билд #47 — первая,
        // имя — билд #49), 1 = «Кванты» (ритмика, Вход), 2 = «Тоны» (мелодика, Выход),
        // 3 = ABC (замечание 8; билд #35, п.3 — переименованы).
        // Билд #48: активная вкладка хранится в prefs (возврат к той, что
        // выбрал пользователь); скрытая «ABC» не может быть активной.
        var notesTab by remember {
            mutableStateOf(if (!prefs.showAbc && prefs.notesTab == 3) 2 else prefs.notesTab)
        }
        // Спектрограмма текущего материала — файла или свежей записи
        // (билд #48): считается сразу при появлении материала, а не при
        // прогоне, — вкладка «Спектр» видна до транскрипции
        var inputSpec by remember { mutableStateOf<Spectrogram?>(null) }
        var specBusy by remember { mutableStateOf(false) }
        // ☰-меню «Гистограмма»: гамма цветов спектрограммы (билд #49)
        var gamma by remember { mutableStateOf(Gamma.byId(prefs.gamma)) }
        var showAbc by remember { mutableStateOf(prefs.showAbc) } // ☰-меню «Вид»: «ABC-notation» (билд #35, п.2)
        var exportFmt by remember { mutableStateOf(prefs.exportFmt) } // «Экспорт» низа: последний формат (п.6)
        // ☰-меню «Файл признаков» (билд #38, замечание «б»): автор записи —
        // попадает в «meta.author» файла признаков прогона (пусто = не указан)
        var author by remember { mutableStateOf(prefs.author) }
        var selectedKey by remember { mutableStateOf<Long?>(null) } // выделенная нота (п.4): noteKeyOf — рамка на «Тонах»
        var tScale by remember { mutableStateOf(prefs.tScale) } // гистограмма: секунд видно в окне канвы, 1..10 (3.0)
        // Фильтр нот (билд #46, замечание «б» приёмки #45): границы питча,
        // ноты вне которых скрыты на «Тонах» и в ABC и не экспортируются
        // («Кванты» — Вход — не фильтруются)
        var pitchLo by remember { mutableStateOf(prefs.pitchLo) }
        var pitchHi by remember { mutableStateOf(prefs.pitchHi) }
        // «Пресет:» наименование — последний применённый/сохранённый пресет
        // виден при старте (билд #38, замечание «д»: пресет был, но не
        // отображался — поле не загружалось); для сохранения — подставляется
        // при применении
        var presetNameText by remember { mutableStateOf(prefs.presetName ?: "") }
        // Пользовательские пресеты — data-storage паттерн: desktop = файл в
        // ~/.v2m рядом с prefs.properties (см. PresetStore), единый источник
        // имен фабричных — код (FACTORY_PRESETS)
        val presetStore = remember {
            PresetStore(dataPath("presets.properties"))
        }
        val scope = rememberCoroutineScope()

        val current: Version? = versions.getOrNull(selected)

        fun savePrefs() {
            Preferences.save(params, keySel, smoothingWindow, pitchMedianWindow, instrument, clef, anacrusis,
                listenExternal, midiVolume, wavVolume, sections, darkTheme, showAbc, notesTab,
                gamma.id, exportFmt, author,
                presetNameText.trim().takeIf { it.isNotEmpty() }, // пусто = пресет не хранится
                tScale, pitchLo, pitchHi, lastWavDir, lastMidiDir, lastXmlDir)
        }

        /** Состояние секции панели в prefs (билд #52, п.6 приёмки #51). */
        fun sectionState(id: String, default: Boolean) = sections[id] ?: default
        fun setSection(id: String, open: Boolean) { sections = sections + (id to open) }

        /** Применить пресет (замечание 2): дефолты движка + диффы пресета;
         *  instrument (program) остаётся как выбран в «Экспорте» — единый
         *  источник инструмента (params.program может быть устаревшим). */
        fun applyPreset(p: Preset) {
            params = presetParams(p, instrument - 1)
            keySel = presetKeySel(p)
            smoothingWindow = presetSmoothing(p)
            pitchMedianWindow = presetPitchMedian(p)
            presetNameText = p.name
            savePrefs() // имя применённого пресета — сразу в prefs (замечание «д»)
        }

        /** Все доступные пресеты для списка «Открыть»: пользовательские
         *  (перекрывают фабричные с тем же именем — «перезапись имени») +
         *  остальные фабричные. */
        fun presetChoices(): List<Preset> {
            val user = presetStore.list()
            val userNames = user.map { it.name }.toSet()
            return user + FACTORY_PRESETS.filterNot { it.name in userNames }
        }

        /** Сохранить текущие настройки как пресет с именем из поля
         *  наименования (дифф от дефолтов движка). */
        fun savePreset() {
            val name = presetNameText.trim()
            if (name.isEmpty()) {
                error = Strings.presetNoName
                return
            }
            presetStore.save(Preset(name, diffFromDefaults(params, keySel, smoothingWindow, pitchMedianWindow)))
            presetNameText = name
            savePrefs() // имя сохранённого пресета — сразу в prefs (замечание «д»)
        }

        /** Key of the selected version for display/export: the explicit
         *  «Тональность» choice when set, otherwise the auto-detected one. */
        fun effectiveKey(report: String): KeyInfo? =
            if (keySel == 0) parseKeyFromReport(report) else keyFromSelection(keySel)

        /** MIDI bytes as exported: normalized note events (no repeated
         *  attacks / stray releases — MuseScore misreads the tempo of such
         *  files), instrument patch + final tempo/size/key overrides.
         *  [muted] (билд #35) — заглушенные [X] ноты: не звучат и не
         *  экспортируются («ноты нулевой длины не экспортируются», п.6);
         *  фильтр [pitchLo..pitchHi] (билд #46) применяется здесь же —
         *  ед. точка: прослушивание и все форматы экспорта консистентны. */
        fun exportMidi(midi: ByteArray, key: KeyInfo?, muted: Set<Long> = emptySet()): ByteArray =
            finalizeMidi(normalizeMidi(patchProgram(midi, instrument), muted, pitchLo..pitchHi),
                finalTempoOverride, finalSizeOverride, key)

        DisposableEffect(Unit) {
            onDispose { savePrefs() }
        }

        // Persist on every change so an abrupt exit (crash, kill) loses nothing.
        LaunchedEffect(params, keySel, smoothingWindow, pitchMedianWindow, instrument, clef, anacrusis, listenExternal, midiVolume, wavVolume, sections, darkTheme, showAbc, notesTab, gamma, exportFmt, author, tScale, pitchLo, pitchHi) { savePrefs() }

        // Громкость MIDI — в плеер (билд #51): при старте (значение из prefs)
        // и на каждое движение слайдера; setVolume применяет CC7 и к уже
        // звучащему воспроизведению, поэтому перезапуск не нужен
        LaunchedEffect(midiVolume) { Platform.midi.setVolume(midiVolume) }

        // Громкость WAV — в плеер записи (билд #52, п.3 приёмки #51): значение
        // читается писателем на каждом блоке, перезапуск не нужен
        LaunchedEffect(wavVolume) { Platform.wav.volume = wavVolume / WAV_VOLUME_DIVISOR }

        /** Спектрограмма материала (билд #48): сырой вход ([pcm], [sr]) —
         *  выбранный файл или законченная запись. Считается сразу при
         *  появлении материала, поэтому вкладка «Спектр» показывает обзор до
         *  прогона. [current] проверяется по завершении (главный поток):
         *  результат устаревшего материала не подменяет новый. Сбой обзора
         *  не мешает работе — вкладка покажет «(результатов нет)». */
        fun computeSpectrogram(pcm: FloatArray, sr: Int, current: () -> Boolean) {
            specBusy = true
            scope.launch {
                val s = withContext(Dispatchers.Default) {
                    runCatching { V2mEngine.spectrogram(pcm, sr) }.getOrNull()
                }
                if (current()) {
                    inputSpec = s
                    specBusy = false
                }
            }
        }

        /** Сохранение записи в WAV (этап 4б: место выбирает платформа —
         *  desktop JFileChooser, Android SAF). Успех — [recSaved]; отмена или
         *  сбой — запись остаётся несохранённой.
         *  Билд #57 (п.2б приёмки #56): существующий файл не перезаписывается
         *  молча — подтверждение «Заменить?» («Другое имя» возвращает к
         *  диалогу выбора). [onDone] — продолжение действия, ждавшего
         *  сохранения (см. [askUnsaved]); вызывается только после успеха.
         *  Объявлена до [chooseWav] и [onRecClick]: локальные функции Kotlin
         *  не имеют forward-ссылок. */
        /** Диалог «Заменить?» — приостанавливает вызывающую корутину до ответа
         *  (этап 4б: Compose AlertDialog вместо JOptionPane). Объявлена до
         *  [saveRecording]: у локальных функций Kotlin нет forward-ссылок. */
        suspend fun askOverwrite(name: String): Overwrite {
            val answer = CompletableDeferred<Overwrite>()
            askOverwriteName = name
            overwriteAnswer = answer
            return try {
                answer.await()
            } finally {
                askOverwriteName = null
                overwriteAnswer = null
            }
        }

        fun saveRecording(onDone: () -> Unit = {}) {
            val r = rec ?: return
            // Билд #45: имя могло быть стёрто в поле (recName = "") — пустое
            // имя не подставлять в диалог
            val suggested = recName?.takeIf { it.isNotBlank() } ?: "rec.wav"
            scope.launch {
                var startKey = lastWavDir
                while (true) {
                    val target = Platform.files.chooseSaveTarget(
                        Strings.saveRecTitle, suggested, startKey,
                        listOf(SaveFormat("wav", ".wav", "wav")),
                    ) ?: return@launch
                    if (target.exists) {
                        when (askOverwrite(target.name)) {
                            Overwrite.OtherName -> { startKey = target.dirKey; continue }
                            Overwrite.Cancel -> return@launch
                            Overwrite.Replace -> Unit
                        }
                    }
                    lastWavDir = target.dirKey
                    val fail = target.write(encodeWavMono(r.pcm, r.sr))
                    if (fail != null) {
                        error = fail
                        return@launch
                    }
                    recSaved = true
                    savePrefs()
                    onDone()
                    return@launch
                }
            }
        }

        /** Билд #56 (п. «б» приёмки #55): перед действием, теряющим
         *  несохранённую запись («Запись», «Выбрать WAV», закрытие окна), —
         *  вопрос «Сохранить?». [onProceed] вызывается сразу, если терять
         *  нечего, иначе — после ответа («Сохранить» с успешным сохранением
         *  либо «Не сохранять»); «Отмена» и отменённый диалог файла действие
         *  не продолжают — материал не теряется молча. */
        fun askUnsaved(onProceed: () -> Unit) {
            if (rec == null || recSaved) {
                onProceed()
                return
            }
            askSaveNext = onProceed
            askSave = true
        }

        // Билд #57 (п.2в приёмки #56): закрытие окна спрашивает о несохранённой
        // записи тем же вопросом «Сохранить?» — колбэк забирает Main.kt
        // (onCloseRequest). Стоит после askUnsaved: у локальных функций Kotlin
        // нет forward-ссылок. Лямбда захватывает MutableState, поэтому читает
        // актуальные rec/recSaved в момент закрытия.
        DisposableEffect(closeGuard) {
            closeGuard.confirm = { onProceed -> askUnsaved(onProceed) }
            onDispose { closeGuard.confirm = null }
        }

        /** Новый входной материал (загрузка или запись): экспортные значения
         *  прошлого входа не наследуются. Финальный темп берётся из ручного
         *  темпа секции «Ритмика» (0 = авто), затакт сбрасывается (п. «г.1»). */
        fun resetForNewInput() {
            val bpm = params.tempoBpm
            finalTempoOverride = if (bpm > 0f) bpm.toDouble() else null
            finalTempoText = if (bpm > 0f) fmt(bpm.toDouble(), 0) else ""
            finalTempoDetected = Strings.auto
            anacrusis = 0
            anacrusisText = "0"
        }

        fun chooseWav() {
            // Билд #57 (п.2а приёмки #56): «Сохранить?» — сразу по нажатию, до
            // диалога выбора файла (было — после: файл выбирался, потом
            // отменялся вместе с действием)
            askUnsaved {
                scope.launch {
                    val picked = Platform.files.pickWav(Strings.loadTitle, lastWavDir)
                        ?: return@launch
                    val bytes = picked.bytes
                    wavBytes = bytes
                    wavName = picked.name
                    wavDurSec = wavDurationSec(bytes) // для таймера в покое (замечание «б» приёмки #44)
                    rec = null; recName = null; recSaved = false // явный выбор файла отменяет непосохранённую запись
                    Platform.wav.stop(); recPlaying = false // и её воспроизведение (п.1 приёмки #43)
                    // Новый материал: темп экспорта — из «Ритмики», затакт → 0
                    resetForNewInput()
                    error = null
                    lastWavDir = picked.dirKey
                    savePrefs()
                    // Спектрограмма нового материала (билд #48) — сразу, без прогона
                    inputSpec = null
                    val (pcm, sr) = withContext(Dispatchers.IO) {
                        runCatching { readWavMono(bytes) }.getOrNull()
                    } ?: return@launch
                    computeSpectrogram(pcm, sr) { wavBytes === bytes && rec == null }
                }
            }
        }

        // Автоимя записи — присваивается в onRecClick при нажатии «Запись»
        // и только если имя отсутствует (замечание 3 приёмки #43; после
        // успешной записи не меняется). Маска: без «rec_», века и секунд,
        // суффикс «_v2m» — «260909_1315_v2m.wav». Урок #42: буквы вне кавычек
        // SimpleDateFormat читает как символы паттерна («illegal pattern
        // character 'r'» — падение в #41): текстовые части — строго в
        // кавычках литерала. Объявлена до onRecClick (локальные fun
        // без forward-ссылок — ошибка компиляции, если вызвать раньше).
        fun autoRecName(): String = formatRecName(nowEpochMillis())

        // Р14: клик по кнопке записи — фазы Idle → Countdown → Recording.
        // Билд #41: debug-метки; страховка — если фаза Recording, а захват
        // ещё не начался (capture == null), клик сбрасывает фазу в Idle
        // (иначе она застревала в Recording навсегда).
        fun onRecClick() {
            when (recPhase) {
                RecPhase.Idle -> {
                    // Билд #56 (п. «а» приёмки #55): перед новой записью —
                    // «Сохранить?», если прежняя запись не сохранена в файл
                    // (успех новой записи затрёт rec); отказ — действие отменено
                    askUnsaved {
                        error = null; recPhase = RecPhase.Countdown; recCountdown = 1
                        // Билд #44 (замечание 3а приёмки #43): имя — при нажатии
                        // «Запись» и только если имя отсутствует (есть данные —
                        // имя не менять; после успеха записи тоже не трогать).
                        // Билд #45 (замечание «г»): поле стало изменяемым — стёртое
                        // в нём имя (пустая строка) тоже заменяется автоименем.
                        if (recName.isNullOrBlank()) recName = autoRecName()
                        // Прослушка записи умолкает: её звук попал бы в микрофон
                        Platform.wav.stop(); recPlaying = false
                        Log.d("rec", "клик: Idle → Countdown (отсчёт 1..0)")
                    }
                }
                RecPhase.Countdown -> {
                    recPhase = RecPhase.Idle
                    Log.d("rec", "клик: Countdown → Idle (отмена отсчёта)")
                }
                RecPhase.Recording -> {
                    val c = capture
                    if (c == null) {
                        recPhase = RecPhase.Idle
                        Log.d("rec", "клик: стоп — захват ещё не начат, фаза → Idle")
                    } else {
                        c.stop()
                        Log.d("rec", "клик: стоп — нативный стоп-флаг (read вернётся ≤150 мс)")
                    }
                }
            }
        }

        // Р14: отсчёт 2 с — отдельным эффектом от захвата (билд #41:
        // в #40 смена recPhase на Recording ВНУТРИ эффекта записи
        // перезапускала LaunchedEffect(recPhase) — Compose отменял корутину
        // на ближайшей приостановке (withContext): захват не стартовал
        // (полоса: уровень 0) либо фаза навсегда застревала в Recording
        // (кнопка «стоп» не работала). Здесь фаза меняется последним
        // действием; смена фазы нажатием отменяет отсчёт.
        LaunchedEffect(recPhase) {
            if (recPhase != RecPhase.Countdown) return@LaunchedEffect
            Log.d("rec", "отсчёт: 1..0 (2 с)")
            // Билд #56 (п. «а» приёмки #55): −0:01..−0:00 вместо −0:03..−0:01
            // (отсчёт 2 с), дальше запись стартует с 0:00
            for (n in 1 downTo 0) {
                recCountdown = n
                delay(1000)
                if (recPhase != RecPhase.Countdown) {
                    Log.d("rec", "отсчёт: отменён")
                    return@LaunchedEffect
                }
            }
            Log.d("rec", "отсчёт: кончился — фаза → Recording (эффект захвата стартует)")
            recPhase = RecPhase.Recording
        }

        // Р14: захват (до нажатия «стоп» или 60 с). Отдельный эффект: живёт
        // всю запись, recPhase меняет только по завершении (finally) — ключ
        // эффекта не меняется изнутри, отмены нет. При отмене эффекта извне
        // (сброс фазы кликом) finally закрывает линию.
        LaunchedEffect(recPhase) {
            if (recPhase != RecPhase.Recording) return@LaunchedEffect
            val mic = Platform.newCapture()
            try {
                val problem = withContext(Dispatchers.IO) { mic.open() }
                if (problem != null) {
                    Log.d("rec", "open не удался: $problem")
                    error = Strings.recUnavailable + if (problem.isBlank()) "" else " ($problem)"
                    return@LaunchedEffect
                }
                Log.d("rec", "open ok — старт record()")
                capture = mic
                val result = withContext(Dispatchers.IO) { mic.record(60_000L) }
                if (result != null) {
                    Log.d("rec", "запись готова: ${result.pcm.size} сэмплов ≈ " +
                        "${result.pcm.size / result.sr} с")
                    rec = result
                    // Новая запись — новый материал: темп экспорта из
                    // «Ритмики», затакт → 0 (п. «г.1» 2026-11-15)
                    resetForNewInput()
                    // Имя уже назначено при старте записи (замечание 3а
                    // приёмки #43) — после успеха не меняется.
                    recSaved = false
                    // Спектрограмма записи (билд #48) — сразу по окончании
                    // захвата: вкладка «Спектр» готова до прогона
                    inputSpec = null
                    computeSpectrogram(result.pcm, result.sr) { rec === result }
                } else {
                    Log.d("rec", "запись: данных нет (result == null)")
                }
            } finally {
                if (capture === mic) capture = null
                mic.stop() // любой исход (стоп/ошибка/отмена) — линия закрыта
                if (recPhase == RecPhase.Recording) {
                    recPhase = RecPhase.Idle
                    Log.d("rec", "захват завершён — фаза → Idle")
                }
            }
        }

        // Таймер записи (билд #40): секунды записи вверх от 0:00 (текст —
        // из recPhase/recCountdown/recElapsed); автостоп на 60-й секунде
        // (лимит в record() остаётся страховкой). Запись стартует при
        // показе «0:00» — сразу после отсчёта −0:01..−0:00 (билд #56).
        LaunchedEffect(recPhase) {
            if (recPhase != RecPhase.Recording) return@LaunchedEffect
            recElapsed = 0
            AudioLevel.mic = 0f // свежая запись — уровень с нуля
            while (recPhase == RecPhase.Recording) {
                delay(1000)
                recElapsed++
                if (recElapsed >= 60) capture?.stop()
            }
        }

        // Позиция воспроизведения (п.5 приёмки #43): пока играет запись
        // (WavPlayer) или версия (MidiPlayer) — публикует секунды от начала
        // в playPosSec 10 раз/с; её читают семисегментный таймер (п.5а) и
        // полоска канваса гистограммы (п.5б, NoteChart.playPosSec).
        LaunchedEffect(recPlaying, playing) {
            if (!recPlaying && !playing) {
                playPosSec = -1f
                return@LaunchedEffect
            }
            while (recPlaying || playing) {
                playPosSec = (if (recPlaying) Platform.wav.positionSec else Platform.midi.positionSec).toFloat()
                delay(100)
            }
            playPosSec = -1f
        }

        // Полоса уровня (билд #40): сглаженный уровень источника — запись
        // (RMS микрофона), воспроизведение записи (п.1 приёмки #43: RMS из
        // WavPlayer — тоже AudioLevel.mic) или громкость нот MIDI; подъём
        // быстрый, спад медленный (VU). По окончании — плавно гаснет.
        // Debug-метка [meter] (билд #41): уровень раз в секунду — что именно
        // видит полоса (для калибровки порогов и проверки источника).
        LaunchedEffect(recPhase, playing, recPlaying) {
            var disp = 0f
            var lastLog = 0L
            while (recPhase == RecPhase.Recording || playing || recPlaying || disp > 0.004f) {
                val raw = if (recPhase == RecPhase.Recording || recPlaying) AudioLevel.mic else AudioLevel.midi
                val k = if (raw > disp) 0.45f else 0.08f
                disp += (raw - disp) * k
                meterLevel = disp
                val now = nowEpochMillis()
                if (disp > 0.004f && now - lastLog >= 1000) {
                    lastLog = now
                    val src = when {
                        recPhase == RecPhase.Recording -> "микрофон"
                        recPlaying -> "запись (воспроизведение)"
                        else -> "MIDI-ноты"
                    }
                    Log.d("meter", "полоса: ${fmt(disp, 4)} " +
                        "(${fmt(levelDb(disp), 1)} dBFS), источник: $src")
                }
                delay(40)
            }
            meterLevel = 0f
        }

        fun transcribe() {
            // Вход (Р14): свежая запись с микрофона — в приоритете над файлом;
            // ядро принимает PCM из памяти, файл не участвует.
            val (pcm, sr) = rec?.let { it.pcm to it.sr }
                ?: wavBytes?.let { readWavMono(it) }
                ?: return
            val inputName = recName ?: wavName ?: return
            busy = true
            error = null
            // Инструмент «Экспорта» — единый источник (в отчёт/JSON); сглаживание
            // контура (билд #52, п.5 приёмки #51) — из своего слайдера «Мелодики»,
            // в Params оно отдельным каналом, как keySel (см. Preferences)
            params = params.copy(program = instrument - 1, smoothingWindow = smoothingWindow,
                pitchMedianWindow = pitchMedianWindow)
            scope.launch(Dispatchers.Default) {
                try {
                    // «Вход» (замечание 8): повторный прогон с нейтральной
                    // мелодикой — результаты обработки ритмических параметров.
                    // При нейтральной мелодике прогон не нужен: Вход = Выход.
                    val midiIn: ByteArray?
                    val notesIn: List<MidiNote>?
                    val reportIn: String?
                    if (melodyNeutral(params)) {
                        midiIn = null; notesIn = null; reportIn = null
                    } else {
                        val m = V2mEngine.transcribe(pcm, sr, neutralMelody(params))
                        midiIn = m
                        notesIn = m?.let { runCatching { parseMidiSong(it).notes }.getOrNull() }
                        reportIn = V2mEngine.lastReport()
                    }
                    // Кадровая сводка (билд #38, замечание «в»): извлекается из
                    // ядра всегда, при любых параметрах (считается из сырых
                    // тензоров, до пост-обработки); вопрос включения её в
                    // экспорт решает пользователь типом «.mid + признаки».
                    // Трек (имя файла без расширения) и автор (☰-меню) —
                    // метаданные «meta» сводки.
                    val bytes = V2mEngine.transcribe(pcm, sr, params,
                        track = inputName.removeSuffix(".wav"),
                        author = author.ifBlank { null })
                    if (bytes == null) {
                        error = Strings.transcribeFailed
                    } else {
                        val song = runCatching { parseMidiSong(bytes) }.getOrNull()
                        if (song != null) {
                            // Целое представление: поле принимает только цифры
                            // (с «120.0» редактирование невозможно, 2026-11-14)
                            finalTempoDetected = fmt(song.tempoBpm, 0)
                            if (finalTempoOverride == null) finalTempoText = finalTempoDetected
                            finalSizeDetected = "${song.tsNum}/${song.tsDen}"
                        }
                        // Спектрограмма входа (билд #47/#48) — уже посчитана
                        // по материалу (вкладка «Спектр»); версия лишь
                        // запоминает её для истории. Если расчёт ещё идёт,
                        // вкладка покажет его по завершении (inputSpec).
                        val spec = inputSpec
                        // Обработанный материал (билд #50, п.2 модели RAW):
                        // те же эффекты «Обработки», что получила модель
                        // (v2m_process_audio), — по ним вкладка «Спектр»
                        // показывает результат обработки (п.3), нажатие на
                        // канву возвращает RAW (п.4). Отчёт и кадровая сводка
                        // снимаются до расчёта: его вызовы их не трогают
                        val report = V2mEngine.lastReport()
                        val framesJson = V2mEngine.lastFramesJson()
                        val specOut = runCatching {
                            V2mEngine.processAudio(pcm, sr, params)
                                ?.let { V2mEngine.spectrogram(it, V2mEngine.SAMPLE_RATE) }
                        }.getOrNull()
                        val v = Version(
                            midi = bytes,
                            notes = song?.notes ?: emptyList(),
                            report = report,
                            wavName = inputName,
                            params = params,
                            midiIn = midiIn,
                            notesIn = notesIn,
                            reportIn = reportIn,
                            framesJson = framesJson.ifBlank { null },
                            spec = spec,
                            specOut = specOut,
                        )
                        versions = versions + v
                        selected = versions.size - 1
                        selectedKey = null // новая транскрипция снимает выделение (п.4)
                    }
                } catch (e: Exception) {
                    error = e.message ?: e.toString()
                } finally {
                    busy = false
                    savePrefs()
                }
            }
        }

        fun listen() {
            val v = versions.getOrNull(selected) ?: return
            error = null
            // Взаимоисключение с ▶ записи (п.1 приёмки #43): версия и запись
            // одновременно не звучат
            Platform.wav.stop(); recPlaying = false
            val midi = exportMidi(v.midi, effectiveKey(v.report), v.muted)
            if (listenExternal) { // во внешней программе: открыть файл; остановить встроенный плеер, если звучит
                Platform.midi.stop()
                playing = false
                playExternally(midi)?.let { error = it }
                return
            }
            if (playing) { // повторное нажатие во время звучания — остановка
                Platform.midi.stop()
                playing = false // stop() не вызывает onEnd: сбрасываем сами
                return
            }
            val err = Platform.midi.play(midi) { playing = false }
            if (err == null) playing = true else error = err
        }

        /** ▶ источника (п.1 приёмки #43; замечание «б» приёмки #44 — и для
         *  внешнего wav): воспроизведение свежей записи (WavPlayer), а если
         *  её нет — загруженного файла (чтение с диска синхронно, как в
         *  transcribe: файлы источников малы). Повторное нажатие — стоп;
         *  [listen] умолкает, чтобы версия и запись не звучали вместе. */
        fun recListen() {
            error = null
            // Во время записи ▶ сначала останавливает захват; прослушивание
            // стартует по готовности данных (эффект ниже)
            if (recPhase == RecPhase.Recording) {
                playAfterStop = true
                capture?.stop()
                return
            }
            if (recPlaying) {
                Platform.wav.stop()
                recPlaying = false // stop() не вызывает onEnd: сбрасываем сами
                return
            }
            val ps = rec?.let { it.pcm to it.sr }
                ?: wavBytes?.let { b ->
                    try {
                        readWavMono(b)
                    } catch (e: Exception) {
                        error = e.message ?: e.toString()
                        return
                    }
                }
                ?: return
            Platform.midi.stop() // версия не звучит поверх записи
            playing = false
            val err = Platform.wav.play(ps.first, ps.second) { recPlaying = false }
            if (err == null) recPlaying = true else error = err
        }

        // ▶, нажатый во время записи: захват остановлен; когда эффект записи
        // переводит фазу в Idle (данные уже в rec), играем готовую запись.
        LaunchedEffect(recPhase, playAfterStop) {
            if (recPhase == RecPhase.Idle && playAfterStop) {
                playAfterStop = false
                if (rec != null) recListen()
            }
        }

        /** Play one of the bundled sound samples, transformed per the
         *  acceptance (п.18): [bpm] retempos the metronome sample to the
         *  tempo slider, [key] transposes the tonica sample into the chosen
         *  key (its tempo is fixed at 180 in the file). The buttons are
         *  disabled in the «Авто» state, so at most one transform applies.
         *  Read failures are shown as [error]. */
        fun playSample(resPath: String, bpm: Double? = null, key: KeyInfo? = null) {
            error = null
            scope.launch {
                val midi = try {
                    readSampleBytes(resPath)
                } catch (e: Exception) {
                    error = e.message ?: e.toString()
                    return@launch
                }
                val prepared = when {
                    bpm != null -> rewriteSample(midi, tempoBpm = bpm)
                    key != null -> transposeSample(midi, key)
                    else -> midi
                }
                Platform.midi.play(prepared)?.let { error = it }
            }
        }

        // Count-in clicks in the selected tempo (disabled at «Авто» = 0)
        fun playMetronome() = playSample("files/counIn.mid", bpm = params.tempoBpm.toDouble())

        // Tonica in the chosen key (disabled at «Авто» = 0), tempo 180
        fun playTriad() = playSample("files/tonica.mid", key = keyFromSelection(keySel))

        // Click on a note in «Звучание» (замечание 8): the tone itself —
        // pitch, loudness, stock 1/8 s duration, the instrument selected in
        // «Экспорт» (замечание А.М. 2026-09-06: клик-звук играл не тем
        // инструментом — params.program отставал от выбора instrument).
        // A new tone replaces any current playback (MidiPlayer.play).
        // [cents] (билд #35) — микротон ноты (% полутона): клик по столбику
        // «Тонов» звучит с её бендом, звук правки [<]/[>] — чистый тон (0).
        fun playNoteTone(pitch: Int, velocity: Int, cents: Float = 0f) {
            error = null
            val err = Platform.midi.play(noteToneMidi(pitch, velocity, instrument - 1, cents))
            // Журнал (билд #33): что произошло по клику — тон, инструмент
            // экспорта (0..127 GM) и ошибка плеера, если есть.
            if (Log.DEBUG) {
                Log.d("tone", "играю p=$pitch v=$velocity микротон=$cents инструмент=${instrument - 1}" + (err?.let { ", ошибка: $it" } ?: ""))
            }
            err?.let { error = it }
        }

        /** Кнопка «Экспорт» низа (п.6; билд #36, п.3; билд #38): диалог
         *  сохранения со списком допустимых форматов — .mid / .mid + признаки
         *  / .musicxml / .abc (тип выбирает пользователь в диалоге, замечание
         *  «г»: на самой кнопке формата нет; выбранный формат запоминается в
         *  prefs как exportFmt). Этап 4б: диалог и запись — через
         *  [Platform.files] (desktop JFileChooser, Android SAF).
         *  «mid+ctx» (замечание «в»): .mid и рядом файл кадровых признаков
         *  <имя>.frames.json (сводка в прогоне всегда, файл — по выбору;
         *  на Android «рядом» недоступно — [SaveTarget.sibling]).
         *  Заглушенные ноты в экспорт не попадают (normalizeMidi с
         *  [v.muted]; .abc — тем же фильтром). */
        fun exportVersion(v: Version) {
            val key = effectiveKey(v.report)
            val formats = Preferences.EXPORT_FORMATS.map { fmt ->
                SaveFormat(fmt, Strings.EXPORT_FMT_NAMES[fmt] ?: fmt, Preferences.exportExt(fmt))
            }
            val suggested = (wavName?.substringBeforeLast('.') ?: "result") + "." + Preferences.exportExt(exportFmt)
            val startKey = if (exportFmt == "musicxml") lastXmlDir else lastMidiDir
            scope.launch {
                val target = Platform.files.chooseSaveTarget(
                    Strings.exportDialogTitle, suggested, startKey, formats,
                ) ?: return@launch
                val fmt = target.format
                lastMidiDir = target.dirKey
                lastXmlDir = target.dirKey
                exportFmt = fmt
                savePrefs()
                val name = target.name
                val fail = when (fmt) {
                    "mid", "mid+ctx" -> {
                        val json = buildParamsJson(v.wavName, v.params, v.report, key)
                        val mid = anacrusisMidi(exportMidi(v.midi, key, v.muted), anacrusis)
                        val writeFail = target.write(midiWithMetaTrack(mid, json))
                        // Кадровая сводка (билд #38) — рядом с сохраняемым .mid
                        // только по типу «.mid + признаки»
                        if (writeFail == null && fmt == "mid+ctx") {
                            v.framesJson?.let { fj ->
                                val frames = target.sibling(name.removeSuffix(".mid") + ".frames.json")
                                if (frames == null || frames.write(fj.toByteArray()) != null) {
                                    error = Strings.saveFailed(name.removeSuffix(".mid") + ".frames.json")
                                }
                            }
                        }
                        writeFail
                    }
                    "musicxml" -> {
                        // Ядро пишет MusicXML файлом по пути — платформа даёт
                        // временный (desktop — каталог данных, Android — filesDir)
                        val tmp = Platform.files.tempPath("v2m-export.musicxml")
                        val ok = V2mEngine.midiToMusicXml(
                            anacrusisMidi(exportMidi(v.midi, key, v.muted), anacrusis),
                            tmp, clef, key?.fifths ?: 0, anacrusis)
                        // Ядро пишет файл по пути — читаем его через
                        // хранилище платформы (этап 4в: общего файлового API нет)
                        val bytes = if (ok) Platform.storage.readBytes(tmp) else null
                        if (bytes != null) target.write(bytes) else Strings.saveFailed(name)
                    }
                    "abc" -> target.write(exportAbc(
                        anacrusisMidi(exportMidi(v.midi, key, v.muted), anacrusis),
                        v.wavName, key).toByteArray())
                    else -> Strings.saveFailed(name)
                }
                if (fail != null) error = Strings.saveFailed(name)
            }
        }

        /** Панель правки «Тоны» (п.4): шаг [deltaPitch] от кнопок [<]/[>].
         *  Сдвиг создаёт новую версию; заглушенность ноты переносится на
         *  новую высоту; выделение — на новую ноту; звук — только если
         *  нота не заглушена (заглушенная «не может звучать»). */
        fun editNote(v: Version, deltaPitch: Int) {
            val k = selectedKey ?: return
            val n = v.notes.firstOrNull { noteKeyOf(it) == k } ?: return
            // Микротон-семантика (А.М. 2026-09-06): первый шаг с микротон-
            // ноты идёт к чистой высоте ([<] на C+32% — C, [>] — C#);
            // у чистых нот оба шага хроматические.
            val d = when {
                deltaPitch < 0 && n.cents > 0.5f -> 0
                deltaPitch > 0 && n.cents < -0.5f -> 0
                else -> deltaPitch
            }
            val np = (n.pitch + d).coerceIn(0, 127)
            val midi = retuneNoteMidi(v.midi, n.startTick, n.endTick, n.pitch, n.channel, d)
            if (midi === v.midi && np == n.pitch) return // ни высота, ни микротон не изменились
            val song = runCatching { parseMidiSong(midi) }.getOrNull() ?: return
            val wasMuted = k in v.muted
            val newMuted = if (wasMuted) v.muted - k + noteKeyOf(n.startTick, np) else v.muted
            val newV = v.copy(midi = midi, notes = song.notes, muted = newMuted)
            versions = versions.map { if (it === v) newV else it }
            selectedKey = noteKeyOf(n.startTick, np)
            // Озвучка правки — чистый тон новой высоты (если не заглушена)
            if (!wasMuted) playNoteTone(np, n.velocity)
        }

        /** Кнопка [X] (п.4) — «с памятью»: заглушить выделенную ноту
         *  (длительность 0: не звучит, полоска-рамка на гистограмме,
         *  строка нулевой длины в ABC); повторное нажатие возвращает
         *  длительность и озвучивает ноту. */
        fun toggleMute(v: Version) {
            val k = selectedKey ?: return
            if (k !in v.notes.map { noteKeyOf(it) }) return
            val muted = v.muted
            if (k in muted) {
                val n = v.notes.firstOrNull { noteKeyOf(it) == k }!!
                versions = versions.map { if (it === v) v.copy(muted = muted - k) else it }
                playNoteTone(n.pitch, n.velocity, n.cents) // возврат длительности — тон для подтверждения
            } else {
                versions = versions.map { if (it === v) v.copy(muted = muted + k) else it }
            }
        }

        // Surface paints the theme background and sets the content color
        // (dark theme: text/icons switch to the light-on-dark palette).
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colors.background) {
        // BoxWithConstraints — ради maxHeight: высота ☰-панели ограничена
        // окном (дефект 2026-11-14, п. «б»)
        BoxWithConstraints(Modifier.fillMaxSize().then(contentInsets)) {
            // Узкий экран (телефон; 2026-11-27 — Pixel 9a, 376 dp, font_scale
            // 1.3): строки из кнопок и полей не помещаются в один ряд —
            // поля и флаги переносятся на отдельную строку.
            val compact = maxWidth < 600.dp
            Column(Modifier.fillMaxSize()) {
                // Scrollable content area (buttons stick to the bottom)
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                // Полоса уровня записи-воспроизведения (билд #40): 0.9 ширины
                // над строкой входного файла (строка опущена вниз); заливка
                // слева по уровню, цвет зоны (серый/салатовый/малиновый);
                // в молчании невидима. Источники: запись — RMS микрофона,
                // воспроизведение — громкость нот MIDI (см. Level.kt).
                LevelBar(meterLevel, Modifier.fillMaxWidth(0.9f).align(Alignment.CenterHorizontally))

                // Ряд записи (п.2 приёмки #43 — теперь первый): [● запись]
                // [таймер] [▶ записи]; «Выбрать/имя/Сохранить» — вторым рядом
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RecButton(recPhase, recCountdown, ::onRecClick, enabled = !busy)
                    // Таймер (билд #40): отсчёт −0:01..−0:00 до старта (2 с,
                    // билд #56), при
                    // записи 0:00..1:00 вверх; при воспроизведении (п.5а
                    // приёмки #43) — позиция от начала (wav или midi);
                    // в покое — длительность источника: записи, а без неё —
                    // загруженного файла (замечание «б» приёмки #44)
                    SevenSegDisplay(
                        text = when {
                            recPhase == RecPhase.Countdown -> "-0:0$recCountdown"
                            recPhase == RecPhase.Recording -> recClock(recElapsed)
                            recPlaying || playing -> recClock(playPosSec.coerceAtLeast(0f).toInt())
                            else -> rec?.let { recClock(it.pcm.size / it.sr) }
                                ?: wavDurSec?.let { recClock(it) } ?: "0:00"
                        },
                        lit = if (recPhase == RecPhase.Idle && !recPlaying && !playing) 0.3f else 1f)
                    // ▶ источника (п.1 приёмки #43): справа от таймера; играет
                    // запись, а без неё — загруженный файл (замечание «б»
                    // приёмки #44); повторное нажатие — стоп (иконка ▢)
                    val recPlayIcon = if (recPlaying) Icons.Stop else Icons.Play
                    OutlinedButton(onClick = ::recListen,
                        // Во время записи кнопка активна: останавливает захват
                        // и проигрывает готовую запись (п. «а» 2026-11-14);
                        // в отсчёте недоступна — захват ещё не начат.
                        enabled = !busy && (
                            (recPhase == RecPhase.Idle && (rec != null || wavBytes != null)) ||
                                (recPhase == RecPhase.Recording && capture != null)
                            ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        modifier = Modifier.height(CtrlHeight).semantics {
                            contentDescription =
                                if (recPlaying) Strings.recStopListenCd else Strings.recListenCd
                        }) {
                        Icon(recPlayIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                }
                // Ряд файла (п.2 приёмки #43 — второй): [Выбрать WAV] имя [Сохранить].
                // Имя — InlineField в стиле полей пресета/затакта (замечание «1»
                // приёмки #45; раньше был TextField — рамка вокруг поля): показ
                // имени выбранного файла — пока имя не задано записью (recName);
                // правка пишет recName (для [Сохранить] и транскрипта)
                val fileNameField: @Composable (Modifier) -> Unit = { m ->
                    // TextField → InlineField (билд #46): placeholder показывает
                    // «нет файла», но пустую строку не навязывает — как у затакта
                    InlineField(value = recName ?: wavName ?: "",
                        onValueChange = { recName = it },
                        modifier = m,
                        placeholder = Strings.noFile)
                }
                val chooseWavButton: @Composable () -> Unit = {
                    Button(onClick = ::chooseWav, enabled = !busy && recPhase == RecPhase.Idle) {
                        Text(Strings.wavButton)
                    }
                }
                val saveRecordingButton: @Composable () -> Unit = {
                    Button(onClick = ::saveRecording,
                        enabled = rec != null && !recSaved && !busy && recPhase == RecPhase.Idle) {
                        Text(Strings.saveLabel)
                    }
                }
                // Узкий экран: кнопки в ряд, поле имени — во всю ширину ниже
                // (иначе остаток ряда ~40 px и placeholder идёт столбиком).
                if (compact) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            chooseWavButton()
                            Spacer(Modifier.weight(1f))
                            saveRecordingButton()
                        }
                        fileNameField(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        chooseWavButton()
                        fileNameField(Modifier.weight(1f))
                        saveRecordingButton()
                    }
                }

                // Пресеты (замечание 2): метка + [Открыть] (выпадающий список
                // фабричных и пользовательских) + поле имени (вытянуто) +
                // [Сохранить] прижат к правому краю строки (замечание А.М.
                // 2026-09-06: «поле имя и линк [Сохранить] переставить
                // местами, [Сохранить] — в конец экрана»).
                var presetMenuOpen by remember { mutableStateOf(false) }
                var presetChoicesNow by remember { mutableStateOf(listOf<Preset>()) }
                val presetOpenButton: @Composable () -> Unit = {
                    TextButton(onClick = { presetChoicesNow = presetChoices(); presetMenuOpen = true }) {
                        Text(Strings.presetOpen + " ▾", style = MaterialTheme.typography.body2)
                    }
                    DropdownMenu(expanded = presetMenuOpen, onDismissRequest = { presetMenuOpen = false }) {
                        if (presetChoicesNow.isEmpty()) {
                            DropdownMenuItem(onClick = {}) { Text(Strings.noResults, style = MaterialTheme.typography.body2) }
                        }
                        for (p in presetChoicesNow) {
                            DropdownMenuItem(onClick = { applyPreset(p); presetMenuOpen = false }) {
                                Text(p.name, style = MaterialTheme.typography.body2)
                            }
                        }
                    }
                }
                val presetNameField: @Composable (Modifier) -> Unit = { m ->
                    InlineField(value = presetNameText, onValueChange = { presetNameText = it },
                        modifier = m)
                }
                val savePresetButton: @Composable () -> Unit = {
                    TextButton(onClick = ::savePreset) { Text(Strings.saveLabel, style = MaterialTheme.typography.body2) }
                }
                if (compact) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(Strings.presetLabel, style = MaterialTheme.typography.body2)
                            presetOpenButton()
                            Spacer(Modifier.weight(1f))
                            savePresetButton()
                        }
                        presetNameField(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(Strings.presetLabel, style = MaterialTheme.typography.body2)
                        presetOpenButton()
                        presetNameField(Modifier.weight(1f).widthIn(min = 80.dp))
                        savePresetButton()
                    }
                }

                // 0. Обработка — аудиоэффекты перед моделью (билд #50, пп.6–9
                //    приёмки #49): шумоподавитель, НЧ/ВЧ-фильтр (два движка),
                //    «Компрессор-Экспандер» (перенесён из «Ритмики»; метка
                //    переименована билдом #51, сила удвоена — п.1 приёмки #50).
                //    Применяются к сигналу только при «Транскрипт» — до этого
                //    канва «Спектр» и гистограмма не меняются (пп.1–2 модели
                //    RAW); обработанный материал показывается после прогона,
                //    RAW — по нажатию на канву (пп.3–4)
                Collapsible(Strings.secProcessing, sectionState("processing", true),
                    { setSection("processing", it) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ParamGate(Strings.gateLabel, params.gateDb, "gate") { params = params.copy(gateDb = it) }
                        ParamCut(Strings.cutLabel, params.lowCutHz, params.highCutHz, "cutFilter") { lo, hi ->
                            params = params.copy(lowCutHz = lo, highCutHz = hi)
                        }
                        ParamExpComp(Strings.expCompLabel, params.expComp, "expComp") { params = params.copy(expComp = it) }
                    }
                }

                Divider()

                // 1. Ритмика — длительность, атака, темп (свёртываемый).
                // Замечание 3: «Квантизация» стоит перед темпом и допуском;
                // при off (0) темп и допуск недоступны — сетка выключена.
                // Слайдер «Компрессия громкости» убран (решение А.М. по
                // билду #50): параметр остался в движке, пресетах и CLI
                Collapsible(Strings.secRhythm, sectionState("rhythm", true),
                    { setSection("rhythm", it) }) {
                    val quantized = params.quantize != 0
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ParamSlider(Strings.onsetLabel, params.onsetThreshold, "onsetThreshold") { params = params.copy(onsetThreshold = it) }
                        ParamSlider(Strings.frameLabel, params.frameThreshold, "frameThreshold") { params = params.copy(frameThreshold = it) }
                        ParamMs(Strings.minLenLabel, params.minNoteLen, "minNoteLen", { params = params.copy(minNoteLen = it) })
                        ParamMs(Strings.energyLabel, params.energyTol, "energyTol", { params = params.copy(energyTol = it) },
                            minMs = MIN_ENERGY_TOL_FRAMES * FRAME_MS, maxMs = 350f, maxFrames = 30)
                        ParamSelect(Strings.quantizeLabel, Strings.QUANTIZE_OPTIONS, params.quantize, "quantize") { params = params.copy(quantize = it) }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ParamRange(Strings.tempoLabel, params.tempoBpm, 24f..250f, "tempoBpm", Modifier.weight(1f),
                                enabled = quantized,
                                toValue = { r -> val v = r.roundToInt(); if (v <= 24) 0f else v.toFloat() },
                                toPosition = { v -> if (v <= 0f) 24f else v }) { params = params.copy(tempoBpm = it) }
                            // Метроном играет счёт counIn.mid только при выбранном темпе (2а: при «Авто» недоступна)
                            SoundButton(Icons.Metronome, ::playMetronome,
                                Modifier.size(36.dp), enabled = params.tempoBpm > 0)
                        }
                        ParamRange(Strings.toleranceLabel, params.toleranceMs, 0f..200f, "toleranceMs",
                            enabled = quantized) { params = params.copy(toleranceMs = it) }
                    }
                }

                Divider()

                // 2. Мелодика — высотная группа (свёртываемый)
                Collapsible(Strings.secMelody, sectionState("melody", true),
                    { setSection("melody", it) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        // Ширина окна медианного фильтра — только нечётная
                        // (чётную движок игнорирует, п.2 приёмки #52):
                        // положение слайдера поджимается к ближайшему нечётному.
                        // 1 = «выкл» (дефолт с билда #54, п.2 ответа А.М.)
                        ParamInt(Strings.smoothingLabel, smoothingWindow, 1..15, "medianFilter", steps = 6) { smoothingWindow = it or 1 }
                        // «Стабильность питча» (билд #54, Р19): удаление
                        // коротких нот-выбросов по медиане высот соседей
                        ParamInt(Strings.pitchMedianLabel, pitchMedianWindow, 1..7, "pitchMedian", steps = 2) { pitchMedianWindow = it or 1 }
                        ParamInt(Strings.mergeLabel, params.harmonizeMerge, 0..3, "harmonizeMerge", steps = 2) { params = params.copy(harmonizeMerge = it) }
                        // «Колоратура» — инверсия minBendBins: 0..5 в UI, в движок идёт 5 − значение
                        ParamInt(Strings.minBendLabel, (5 - params.minBendBins).coerceIn(0, 5), 0..5, "minBendBins", steps = 4) { params = params.copy(minBendBins = (5 - it).coerceIn(0, 5)) }
                        KeySelector(keySel, { keySel = it }, ::playTriad)
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            ParamSlider(Strings.shiftLabel, params.globalShift, "globalShift", Modifier.weight(1f)) { params = params.copy(globalShift = it) }
                            ParamSlider(Strings.snapLabel, params.modeSnap, "modeSnap", Modifier.weight(1f)) { params = params.copy(modeSnap = it) }
                        }
                        // Узкий экран: флаги столбиком, иначе второй сжимается
                        // до одного символа в строке
                        if (compact) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                ParamCheck(Strings.melodiaLabel, params.useMelodiaTrick, "useMelodiaTrick") { params = params.copy(useMelodiaTrick = it) }
                                ParamCheck(Strings.bendsLabel, params.includePitchBends, "includePitchBends") { params = params.copy(includePitchBends = it) }
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                ParamCheck(Strings.melodiaLabel, params.useMelodiaTrick, "useMelodiaTrick") { params = params.copy(useMelodiaTrick = it) }
                                ParamCheck(Strings.bendsLabel, params.includePitchBends, "includePitchBends") { params = params.copy(includePitchBends = it) }
                            }
                        }
                    }
                }

                error?.let { Text(it, color = MaterialTheme.colors.error, style = MaterialTheme.typography.body2) }

                // 3. Версии — скроллер с радиокнопками (первая серая до первого
                //    результата). История прогонов: новые версии сверху — индекс
                //    версии по порядку прогона idx = size-1-i, выбранный элемент
                //    и его номер В.NN остаются привязаны к версии, а не к позиции.
                Collapsible(Strings.secVersions, sectionState("versions", true),
                    { setSection("versions", it) }) {
                    LazyColumn(Modifier.heightIn(max = 96.dp)) {
                        items(maxOf(versions.size, 1)) { i ->
                            val idx = versions.size - 1 - i
                            val v = versions.getOrNull(idx)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(
                                    selected = v != null && idx == selected,
                                    onClick = { selected = idx; selectedKey = null }, // смена версии снимает выделение
                                    enabled = v != null,
                                )
                                Text(
                                    if (v != null) {
                                        val song = runCatching { parseMidiSong(v.midi) }.getOrNull()
                                        // The key name sits right after the note count so a
                                        // "NN% гарм." figure is read together with the mode
                                        // it was measured against (the "C# lydian" episode).
                                        val key = effectiveKey(v.report)
                                        val keyPart = key?.let { ", ${it.name}" } ?: ""
                                        val harm = harmonyPct(v.notes, key)
                                            ?.let { ", $it% гарм." } ?: ""
                                        Strings.versionRow(
                                            idx + 1, song?.tsNum ?: 0, song?.tsDen ?: 0,
                                            song?.tempoBpm ?: 0.0, v.notes.size,
                                            keyPart, harm, v.wavName)
                                    } else {
                                        Strings.versionNoResult(i + 1)
                                    },
                                    style = MaterialTheme.typography.body2)
                            }
                        }
                    }
                }

                // 4. Отчёт — свёртываемый, только полезное (без Schema error),
                //    текст выделяется для копирования
                Collapsible(Strings.secReport, sectionState("report", false),
                    { setSection("report", it) }) {
                    val v = current
                    if (v != null) {
                        val song = runCatching { parseMidiSong(v.midi) }.getOrNull()
                        val head = buildString {
                            appendLine(Strings.paramsLine(paramsCli(v.params)))
                            appendLine(Strings.fileLine(v.wavName))
                            if (song != null) {
                                appendLine(Strings.tempoLine(song.tempoBpm, song.tsNum, song.tsDen, v.notes.size))
                            }
                            // «Тональность» — только при явном выборе (замечание 4):
                            // при «Авто» ключ автоподбора уже виден строкой
                            // «подбор лада» ниже, дублировать его не надо.
                            if (keySel != 0) {
                                val key = keyFromSelection(keySel)
                                if (key != null) {
                                    appendLine(Strings.keyLine(key.name, key.alterationsText))
                                }
                            }
                            // Native "mode fit:" and "tempo:" lines are shown in
                            // Russian below (Strings.modeFitLine) or dropped as
                            // duplicates — filter them out of the raw report
                            parseModeFit(v.report)?.let {
                                appendLine(Strings.modeFitLine(
                                    it.keyName, it.pct, it.cents, it.strength))
                            }
                            // Строка-сводка кадровых признаков прогона (билд #38):
                            // паспорт записи — тесситура, уверенность, полифония,
                            // атаки, стабильность питча (из v.framesJson)
                            framesSummaryLine(v.framesJson)?.let { appendLine(it) }
                        }
                        val tail = v.report.lines()
                            .filterNot {
                                it.startsWith("mode fit:") || it.startsWith("tempo:") ||
                                    it.startsWith("global shift:")
                            }
                            .joinToString("\n")
                        SelectionContainer {
                            Text(head + (tail.ifEmpty { Strings.empty }), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.body2)
                        }
                    } else {
                        Text(Strings.noResults)
                    }
                }

                // 5. Звучание (переименовано, замечание 5): вкладки
                //    «Вход/Выход/ABC» (замечание 8): Вход — результаты
                //    обработки параметров ритма, Выход — параметров мелодии
                //    (финальный прогон); обе — гистограмма (карта
                //    высота×время). ABC — ноты в abc-нотации (текстовая
                //    таблица, как было всегда). Клик по ноте — её звучание.
                Collapsible(Strings.secNotes, sectionState("notes", true),
                    { setSection("notes", it) }) {
                    val v = current
                    // ABC-таблица строится по отфильтрованному midi (билд #46,
                    // фильтр питч-диапазона): ноты вне границ отсутствуют и
                    // здесь, как и в экспорте; заглушенные «×» остаются
                    // (muted не передаётся — их строки показывает вкладка).
                    // Нет версии — нет и разбора (вкладки «Кванты»/«Тоны»/ABC
                    // покажут «(результатов нет)»); «Спектр» работает всегда.
                    val song = v?.let {
                        runCatching {
                            parseMidiSong(normalizeMidi(it.midi, pitchRange = pitchLo..pitchHi))
                        }.getOrNull()
                    }
                    // Вкладки: высоту Compose рассчитывает по контенту
                    // (жёсткая 34dp — причина «мешания», замечание А.М.
                    // 2026-09-06, 4); отступ от области данных —
                    // вертикальный spacedBy контейнера, не Spacer.
                    // Билд #48: вкладки видны и без результата — «Спектр»
                    // не зависит от прогона (спектрограмма материала)
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // Вкладка ABC скрывается пунктом меню «Вид» (п.2);
                        // чекбокс при скрытии переводит позицию на «Тоны»
                        // «Спектр» (билд #47) — первая: обзор материала, с
                        // которым работает модель (сырое аудио)
                        val tabs = if (showAbc) listOf(0 to Strings.tabSound, 1 to Strings.tabInput, 2 to Strings.tabOutput, 3 to Strings.tabAbc)
                        else listOf(0 to Strings.tabSound, 1 to Strings.tabInput, 2 to Strings.tabOutput)
                        // Вкладки — контурные кнопки (п.3 приёмки #48): активная
                        // в стиле кнопки PLAY (акцентная рамка и текст),
                        // неактивные — приглушённый контур; TabRow Material
                        // тянул тему-заливку и «зацеплялся за тёмную тему»
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((idx, name) in tabs) {
                                val active = notesTab == idx
                                OutlinedButton(
                                    // Смена вкладки снимает выделение ноты (панель правки — «Тоны»)
                                    onClick = { notesTab = idx; selectedKey = null },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    border = BorderStroke(1.dp,
                                        if (active) MaterialTheme.colors.primary
                                        else MaterialTheme.colors.onSurface.copy(alpha = 0.3f)),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = if (active) MaterialTheme.colors.primary
                                        else MaterialTheme.colors.onSurface.copy(alpha = 0.6f)),
                                ) { Text(name, style = MaterialTheme.typography.body2) }
                            }
                        }
                        when (notesTab) {
                            // «Спектр» (билд #47) — спектрограмма входа: обзор
                            // уровня по времени и частоте, с чем пришлось
                            // работать модели. Только показ: ни на транскрипцию,
                            // ни на правки не влияет
                            0 -> {
                                // Версия запоминает обе спектрограммы: RAW
                                // (п.0 модели, билд #48) и обработанную
                                // эффектами «Обработки» (п.3, билд #50);
                                // пока прогонов нет — показывается материал
                                val sRaw = v?.spec ?: inputSpec
                                val s = v?.specOut ?: sRaw
                                when {
                                    // Гамма — из меню; дневная тема: цвета
                                    // инвертируются (проба, п.2 приёмки #48)
                                    s != null && s.frames > 0 ->
                                        // Нажатие на канву показывает RAW
                                        // (п.4: «перерисовывается данными из
                                        // п.0»), отпускание возвращает
                                        // обработанный материал
                                        SpectrogramView(s, tScale, playPosSec = playPosSec,
                                            gamma = gamma, invert = !darkTheme,
                                            holdSpec = sRaw.takeIf { it !== s },
                                            holdLabel = Strings.rawBadge,
                                            // Граница «конец нот» (билд #56, OQ-25):
                                            // по нотам текущей версии; без версии —
                                            // метки нет
                                            notesEndSec = v?.notes?.maxOfOrNull { it.endSec }?.toFloat()
                                                ?: -1f)
                                    specBusy -> Text(Strings.specComputing)
                                    else -> Text(Strings.noResults)
                                }
                            }
                            // Вкладки результата требуют прогона и
                            // разобранного MIDI (билд #48: проверка
                            // здесь, а не вокруг всего блока — «Спектр»
                            // работает без версии)
                            else -> if (v == null || song == null) {
                                Text(if (v == null) Strings.noResults else Strings.parseFailed)
                            } else when (notesTab) {
                                // «Кванты» — гистограмма входа (ритмика): без панели
                                // правки и без заглушений (п.4 — они только у «Тонов»)
                                1 -> {
                                    val notes = v.notesForInput
                                    if (notes.isEmpty()) {
                                        Text(Strings.noResults)
                                    } else {
                                        // Разметка «Вход» — по автоподбору отчёта своего прогона
                                        NoteChart(notes, parseKeyFromReport(v.reportForInput), tScale,
                                            playPosSec = playPosSec, // п.5б: полоска позиции
                                            onNoteClick = { n -> playNoteTone(n.pitch, n.velocity, n.cents) })
                                    }
                                }
                                // «Тоны» — гистограмма выхода (мелодика) с панелью
                                // правки под ней (п.4): клик выделяет ноту рамкой.
                                // Фильтр питч-диапазона (билд #46): ноты вне границ
                                // скрыты — не видны, не звучат и не правятся
                                // (панель: «нет выделения»); «Кванты» не фильтруются
                                2 -> {
                                    val notes = v.notes.filter { it.pitch in pitchLo..pitchHi }
                                    if (notes.isEmpty()) {
                                        Text(Strings.noResults)
                                    } else {
                                        // Разметка «Выход» — по ключу вывода (выбранная
                                        // тональность либо автоподбор)
                                        val key = effectiveKey(v.report)
                                        NoteChart(notes, key, tScale,
                                            mutedKeys = v.muted,
                                            selectedKey = selectedKey,
                                            playPosSec = playPosSec, // п.5б: полоска позиции
                                            onNoteClick = { n ->
                                                // Выделение — по клику; заглушенная нота
                                                // не звучит (возврат звука — повторным [X])
                                                val k = noteKeyOf(n)
                                                selectedKey = k
                                                if (k !in v.muted) playNoteTone(n.pitch, n.velocity, n.cents)
                                            })
                                        EditNotePanel(notes, selectedKey, v.muted,
                                            onDelta = { editNote(v, it) },
                                            onMute = { toggleMute(v) })
                                    }
                                }
                                // ABC — текстовая таблица; нажатие на строке
                                // ноты — её звук (5: попадание точно по
                                // ячейке; 5.1: событие — с начала клика)
                                else -> {
                                    val key = effectiveKey(v.report)
                                    val rows = buildRows(song)
                                    SelectionContainer {
                                        // Таблица — одна строка на ноту; на узком экране
                                        // (font_scale 1.3) строка шире окна: прокрутка
                                        // по горизонтали сохраняет колонки, а не рвёт их
                                        // переносом (дефект 2026-11-28).
                                        Box(Modifier.heightIn(max = 300.dp)
                                            .horizontalScroll(rememberScrollState())) {
                                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                                Text(Strings.notesHeader,
                                                     fontFamily = FontFamily.Monospace,
                                                     style = MaterialTheme.typography.body2,
                                                     color = MaterialTheme.colors.onSurface)
                                                rows.forEach { r ->
                                                // The absolute position in quarters is kept; the bar
                                                // grid is re-computed under the effective signature
                                                // (the export override or the detected one). The row
                                                // measure/beat come from a tsNum-quarters bar grid;
                                                // the *4/tsDen term converts them to real quarters,
                                                // and beatPos uses num*4/den per bar, so a den of 8
                                                // halves the bar (a 6/8 bar is 3 quarters long).
                                                // Заглушенная нота (п.4) занимает строку нулевой
                                                // длительности: «×» вместо множителя, 0.00 с, без
                                                // громкости и без звука по клику.
                                                val effSize = finalSizeOverride ?: (song.tsNum to song.tsDen)
                                                val rowQ = (r.measure - 1.0) * song.tsNum + (r.beat - 1.0)
                                                val qFromStart = rowQ * 4.0 / song.tsDen
                                                val (measure, tilde, frac) = beatPos(qFromStart, effSize.first, effSize.second)
                                                val rowMuted = !r.isRest && noteKeyOf(r.startTick, r.pitch) in v.muted
                                                val cell = if (rowMuted) noteLabel(r.pitch, key) + "×"
                                                else noteCell(r.pitch, r.isRest, r.durationQuarters, key)
                                                val vel = if (r.isRest || rowMuted) "" else r.velocity.toString()
                                                val durSec = if (rowMuted) 0.0 else r.endSec - r.startSec
                                                var rowPressed by remember(r) { mutableStateOf(false) }
                                                Text(
                                                    // The "~" marker occupies a fixed 1-char field so
                                                    // off-grid beats do not shift the measure number.
                                                    Strings.notesRow(tilde, measure, frac, cell, durSec, vel),
                                                    fontFamily = FontFamily.Monospace,
                                                    style = MaterialTheme.typography.body2,
                                                    modifier = if (r.isRest || rowMuted) Modifier else Modifier
                                                        // SelectionContainer на Desktop перехватывает нажатия в
                                                        // Main-пассе — звук и подсветка слушают Initial (п.1:
                                                        // «выбор ноты в режиме таблицы ABC перестал звучать»);
                                                        // подсветка — фоном строки на время нажатия (ripple
                                                        // clickable в Main-пассе не срабатывает — убран)
                                                        .pointerInput(r) {
                                                            awaitEachGesture {
                                                                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                                                                rowPressed = true
                                                                // Звук — с нажатия, не с отпускания (замечание 5.1)
                                                                if (Log.DEBUG) {
                                                                    Log.d("abc", "клик по строке p=${r.pitch} v=${r.velocity}")
                                                                }
                                                                playNoteTone(r.pitch, r.velocity)
                                                                // Держать подсветку до отпускания (все пассы)
                                                                while (true) {
                                                                    val ev = awaitPointerEvent(pass = PointerEventPass.Initial)
                                                                    if (ev.changes.none { it.pressed }) break
                                                                }
                                                                rowPressed = false
                                                            }
                                                        }
                                                        .background(
                                                            if (rowPressed) MaterialTheme.colors.primary.copy(alpha = 0.15f)
                                                            else Color.Transparent)
                                                )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 6. Экспорт — финальный темп/размер, clef, инструмент и кнопки
                //    сохранения (свёртываемый). Значения применяются к байтам
                //    MIDI на лету; на транскрипцию не влияют. Правка темпа
                //    создаёт override (0 или "0/0" возвращает автодетект).
                Collapsible(Strings.secExport, sectionState("export", true),
                    { setSection("export", it) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        var sizeMenuOpen by remember { mutableStateOf(false) }
                        val tempoField: @Composable (Modifier) -> Unit = { m ->
                            InlineField(
                                value = finalTempoText,
                                onValueChange = { s ->
                                    // Текст принимается как введён (только цифры):
                                    // промежуточные значения не отбрасываются,
                                    // иначе курсор двигается, а текст стоит
                                    // (дефект 2026-11-14). Override — только
                                    // для целого 1..300, иначе автодетект.
                                    val digits = s.filter { it.isDigit() }
                                    finalTempoText = digits
                                    val v = digits.toIntOrNull()
                                    finalTempoOverride =
                                        if (v != null && v in 1..300) v.toDouble() else null
                                },
                                modifier = m,
                                placeholder = Strings.auto,
                            )
                        }
                        val sizePicker: @Composable () -> Unit = {
                            TextButton(onClick = { sizeMenuOpen = true }) {
                                Text(
                                    finalSizeOverride?.let { "${it.first}/${it.second}" } ?: finalSizeDetected,
                                    style = MaterialTheme.typography.body2)
                            }
                            DropdownMenu(expanded = sizeMenuOpen, onDismissRequest = { sizeMenuOpen = false }) {
                                DropdownMenuItem(onClick = { finalSizeOverride = null; sizeMenuOpen = false }) {
                                    Text(
                                        if (finalSizeDetected == Strings.auto) Strings.auto
                                        else Strings.autoDetected(finalSizeDetected),
                                        style = MaterialTheme.typography.body2)
                                }
                                for ((name, ts) in Strings.SIZE_OPTIONS) {
                                    DropdownMenuItem(onClick = { finalSizeOverride = ts; sizeMenuOpen = false }) {
                                        Text(name, style = MaterialTheme.typography.body2)
                                    }
                                }
                            }
                        }
                        // Узкий экран: темп и размер — двумя строками, иначе
                        // метка «Размер:» сжимается до переноса по слогам
                        if (compact) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(Strings.finalTempoLabel, style = MaterialTheme.typography.body2)
                                    tempoField(Modifier.width(64.dp))
                                    Text(Strings.bpmUnit, style = MaterialTheme.typography.body2)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(Strings.finalSizeLabel, style = MaterialTheme.typography.body2)
                                    sizePicker()
                                }
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(Strings.finalTempoLabel, style = MaterialTheme.typography.body2)
                                tempoField(Modifier.width(64.dp))
                                Text(Strings.bpmUnit, style = MaterialTheme.typography.body2)
                                Text(Strings.finalSizeLabel, style = MaterialTheme.typography.body2)
                                sizePicker()
                            }
                        }

                        // Ключ (clef) для экспорта MusicXML (скрипичный/басовый)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(Strings.clefLabel, style = MaterialTheme.typography.body2)
                            var clefMenuOpen by remember { mutableStateOf(false) }
                            TextButton(onClick = { clefMenuOpen = true }) {
                                Text(if (clef == 0) Strings.clefTreble else Strings.clefBass,
                                     style = MaterialTheme.typography.body2)
                            }
                            DropdownMenu(expanded = clefMenuOpen, onDismissRequest = { clefMenuOpen = false }) {
                                DropdownMenuItem(onClick = { clef = 0; clefMenuOpen = false }) {
                                    Text(Strings.clefTreble, style = MaterialTheme.typography.body2)
                                }
                                DropdownMenuItem(onClick = { clef = 1; clefMenuOpen = false }) {
                                    Text(Strings.clefBass, style = MaterialTheme.typography.body2)
                                }
                            }
                        }

                        // Затакт: неполный первый такт из N восьмых в экспорте
                        // (0 = выкл, Р5). Применяется к .mid и .musicxml, не к
                        // предпрослушиванию.
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(Strings.anacrusisLabel, style = MaterialTheme.typography.body2)
                            InlineField(
                                value = anacrusisText,
                                onValueChange = { s ->
                                    // Пустой ввод разрешён (замечание 10: затакт
                                    // не давал стереть значение); принимается
                                    // только целое 0..8 (0 = выкл).
                                    if (s.isEmpty()) {
                                        anacrusisText = ""
                                    } else {
                                        val v = s.toIntOrNull()
                                        if (v != null && v in 0..8) {
                                            anacrusisText = v.toString()
                                            anacrusis = v
                                        }
                                    }
                                },
                                modifier = Modifier.width(36.dp),
                            )
                            Text(Strings.anacrusisHint, style = MaterialTheme.typography.body2)
                        }

                        // Инструмент — выбор GM; на транскрипцию не влияет,
                        // применяется при прослушивании и сохранении
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(Strings.instrumentLabel, style = MaterialTheme.typography.body2)
                            var text by remember { mutableStateOf(instrument.toString()) }
                            var menuOpen by remember { mutableStateOf(false) }
                            InlineField(
                                value = text,
                                onValueChange = { s ->
                                    // Пустой ввод разрешён; принимается только
                                    // целое 1..128 (GM). Число можно стереть и
                                    // ввести заново (замечание 10).
                                    if (s.isEmpty()) {
                                        text = ""
                                    } else {
                                        val v = s.toIntOrNull()
                                        if (v != null && v in 1..128) {
                                            text = v.toString()
                                            instrument = v
                                        }
                                    }
                                },
                                modifier = Modifier.width(44.dp),
                            )
                            Text(gmName(instrument), style = MaterialTheme.typography.body2)
                            TextButton(onClick = { menuOpen = true }) { Text(Strings.chooseInstrument + " ▾") }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                // heightIn before verticalScroll: the scrollable must get
                                // bounded constraints, otherwise Compose throws "measured
                                // with an infinity maximum height constraints" (crash on open)
                                Column(
                                    Modifier.widthIn(max = 400.dp).heightIn(max = 420.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    for ((group, items) in GM_INSTRUMENTS) {
                                        Text(group, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.body2,
                                             modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                                        for ((num, name) in items) {
                                            DropdownMenuItem(onClick = { instrument = num; text = num.toString(); menuOpen = false }) {
                                                Text("$num $name", style = MaterialTheme.typography.body2)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Кнопки сохранения переехали вниз (билд #35, п.6:
                        // [Экспорт ▾] у busy-спиннера) — см. exportVersion ниже.
                        // Чекбокс «кадровые признаки» убран (билд #38,
                        // замечание «в»): сводка извлекается всегда, включение
                        // в экспорт — тип «.mid + признаки» в диалоге
                    }
                }
            }

            // Sticky bottom (п.6; билд #36, п.2): три кнопки на всю ширину
            // низа — [Транскрипт] слева, [▶] посредине (растянута
            // weight(1f), с рамкой — «значимая»), [Экспорт] справа (формат
            // выбирается в системном диалоге сохранения, билд #36, п.3).
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // [Транскрипт]: источник — загруженный wav или свежая запись
                // (замечание 4 приёмки #43: после записи кнопка была недоступна —
                // enabled учитывал только наличие файла).
                Button(onClick = ::transcribe,
                    enabled = !busy && (wavBytes != null || rec != null)) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (busy) Strings.busy else Strings.transcribe)
                }
                val playIcon = if (playing) Icons.Stop else Icons.Play
                val playCd = if (playing) Strings.stopIconCd else Strings.listenIconCd
                OutlinedButton(onClick = ::listen,
                    enabled = !busy && versions.isNotEmpty(),
                    modifier = Modifier.weight(1f).height(48.dp)
                        .semantics { contentDescription = playCd },
                    contentPadding = PaddingValues(0.dp)) {
                    Icon(playIcon, contentDescription = null)
                }
                val exportName = Strings.EXPORT_FMT_NAMES[exportFmt] ?: exportFmt
                Button(onClick = { current?.let { exportVersion(it) } },
                    enabled = !busy && versions.isNotEmpty(),
                    modifier = Modifier.semantics {
                        contentDescription = Strings.exportCd(exportName)
                    }) {
                    // Формат на кнопке не показывается (замечание «г»: он виден
                    // типом в окне экспорта); имя формата — только в CD для тестов
                    Text(Strings.exportLabel)
                }
            }
            }

            // Sandwich menu, flush to the window's top-right corner (no
            // padding — the button's corner meets the window's corner). An
            // anchored panel (замечание 1: меню «уехало» влево-вниз) opens
            // below the button, flush to the right edge of the window;
            // a full-window click-catcher behind it closes the menu on any
            // click outside. Options grouped by section: «Слушать» — one
            // checkbox where the «Слушать» button plays (off = in-app
            // player, on = OS MIDI app); «Вид» — the dark theme switch;
            // «Слушать» также несёт аттенюатор MIDI (билд #51, п.2 приёмки #50);
            // «Гистограмма» — the t-scale slider (замечание 7).
            var menuOpen by remember { mutableStateOf(false) }
            // Android: пункт ActionBar инкрементирует menuRequest — повторный
            // тап по ☰ закрывает панель (п. «в.1» 2026-11-15)
            LaunchedEffect(menuRequest) { if (menuRequest > 0) menuOpen = !menuOpen }
            // Открытый инфо-диалог меню (замечание А.М. 2026-09-06, 7)
            var infoDlg by remember { mutableStateOf<InfoDlg?>(null) }
            // Диалог «Автор» (билд #38, замечание «б»): имя автора файла
            // признаков; authorDlgText — редактируемая копия (ввод без
            // применения до [OK])
            var authorDlg by remember { mutableStateOf(false) }
            var authorDlgText by remember { mutableStateOf("") }
            // Диалог «Гамма» (п.1 приёмки #48): выбор гаммы спектрограммы
            var gammaDlg by remember { mutableStateOf(false) }
            if (showMenuButton) {
                SoundButton(Icons.Menu, { menuOpen = true },
                    Modifier.align(Alignment.TopEnd).size(36.dp))
            }
            if (menuOpen) {
                // Click-catcher: any click outside the panel closes the menu
                // (no visual scrim — the panel appears to float)
                Box(Modifier.fillMaxSize().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null) { menuOpen = false })
                Surface(
                    // Ширина панели — 2/3 ширины окна (замечание 1); высота
                    // ограничена окном, содержимое прокручивается (п. «б»
                    // 2026-11-14). Отступ сверху — запас под плавающую ☰; с
                    // ActionBar (Android, showMenuButton = false) кнопка скрыта,
                    // и отступ не нужен (дефект 2026-11-28).
                    Modifier.align(Alignment.TopEnd)
                        .padding(top = if (showMenuButton) 44.dp else 0.dp)
                        .fillMaxWidth(2f / 3f).heightIn(max = maxHeight),
                    shape = MaterialTheme.shapes.medium,
                    elevation = 6.dp,
                ) {
                    Column(
                        Modifier.padding(vertical = 4.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(Strings.listenMenu, fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.body2,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                        MenuCheck(Strings.menuListenExternal, listenExternal) {
                            // Переключение источника: включение внешней программы
                            // останавливает встроенное воспроизведение (если звучит)
                            if (!listenExternal && playing) { Platform.midi.stop(); playing = false }
                            listenExternal = !listenExternal
                            menuOpen = false
                        }
                        // Аттенюатор MIDI (билд #51, п.2 приёмки #50):
                        // выходная громкость встроенного плеера — CC7 всех
                        // каналов синтезатора (MidiPlayer.setVolume).
                        // При внешнем плеере не действует — слайдер выключен.
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                            Text(Strings.menuMidiVolume(midiVolume),
                                style = MaterialTheme.typography.body2)
                            Slider(midiVolume.toFloat(), { midiVolume = it.roundToInt() },
                                valueRange = 0f..127f,
                                enabled = !listenExternal,
                                modifier = Modifier.fillMaxWidth())
                        }
                        // Громкость WAV-воспроизведения (билд #52, п.3 приёмки
                        // #51; шкала — билд #53, п.1 приёмки #52): множитель к
                        // сэмплам ▶ источника (WavPlayer.volume) — запись и
                        // внешний wav. Регистр 0..100 = 0..25 % усиления, см.
                        // WAV_VOLUME_MAX / WAV_VOLUME_DIVISOR (Preferences.kt).
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                            Text(Strings.menuWavVolume(wavVolume),
                                style = MaterialTheme.typography.body2)
                            Slider(wavVolume.toFloat(), { wavVolume = it.roundToInt() },
                                valueRange = 0f..WAV_VOLUME_MAX.toFloat(),
                                modifier = Modifier.fillMaxWidth())
                        }
                        Divider()
                        Text(Strings.viewMenu, fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.body2,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                        MenuCheck(Strings.menuShowAbc, showAbc) {
                            // Скрытие ABC-вкладки переводит позицию на «Тоны»
                            // и снимает выделение ноты (её панель на «Тонах»)
                            if (showAbc && notesTab == 3) {
                                notesTab = 2
                                selectedKey = null
                            }
                            showAbc = !showAbc
                            menuOpen = false
                        }
                        MenuCheck(Strings.menuDarkTheme, darkTheme) {
                            darkTheme = !darkTheme
                            menuOpen = false
                        }
                        Divider()
                        Text(Strings.chartMenu, fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.body2,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                            Text(Strings.chartTScale(tScale),
                                style = MaterialTheme.typography.body2)
                            Slider(tScale, { tScale = it }, valueRange = 1f..10f,
                                modifier = Modifier.fillMaxWidth())
                        }
                        // Диапазон нот (билд #46, замечание «б» приёмки #45):
                        // движки ограничивают появление нот вне границ —
                        // «Тоны»/ABC/экспорт (см. Strings.chartRangeHint);
                        // границы — полутоны MIDI, подпись в нотах (A0..C8)
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                            Text(Strings.chartRange(pitchName(pitchLo), pitchName(pitchHi)),
                                style = MaterialTheme.typography.body2)
                            RangeSlider(
                                value = pitchLo.toFloat()..pitchHi.toFloat(),
                                onValueChange = { r ->
                                    pitchLo = r.start.roundToInt()
                                    pitchHi = r.endInclusive.roundToInt()
                                },
                                valueRange = PITCH_LO_DEFAULT.toFloat()..PITCH_HI_DEFAULT.toFloat(),
                                modifier = Modifier.fillMaxWidth())
                            Text(Strings.chartRangeHint, style = MaterialTheme.typography.body2,
                                color = MaterialTheme.colors.onSurface.copy(alpha = 0.6f))
                        }
                        // Гамма цветов спектрограммы (п.1 приёмки #48):
                        // список из 4 гамм с образцом шкалы — диалогом
                        MenuAction(
                            Strings.menuGamma(gamma.title)) {
                            menuOpen = false
                            gammaDlg = true
                        }
                        Divider()
                        // «Файл признаков» (билд #38): имя автора — в «meta»
                        // сводки кадровых признаков (.frames.json) прогона
                        Text(Strings.framesMenuTitle, fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.body2,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                        MenuAction(
                            Strings.menuAuthor(
                                author.ifEmpty { Strings.authorNone }),
                        ) {
                            authorDlgText = author // форма — с текущим значением
                            menuOpen = false
                            authorDlg = true
                        }
                        Divider()
                        MenuAction(Strings.menuAbout) { menuOpen = false; infoDlg = InfoDlg.About }
                        MenuAction(Strings.menuPrivacy) { menuOpen = false; infoDlg = InfoDlg.Privacy }
                        MenuAction(Strings.menuOss) { menuOpen = false; infoDlg = InfoDlg.Oss }
                    }
                }
            }
            // Инфо-диалоги пунктов меню (замечание А.М. 2026-09-06, 7)
            infoDlg?.let { dlg ->
                when (dlg) {
                    InfoDlg.About -> AlertDialog(
                        onDismissRequest = { infoDlg = null },
                        title = { Text(Strings.menuAbout) },
                        text = {
                            Column {
                                Text("v2m $VERSION", fontWeight = FontWeight.Bold)
                                Text(Strings.aboutText, style = MaterialTheme.typography.body2)
                                Text(Strings.aboutDev, style = MaterialTheme.typography.body2,
                                    modifier = Modifier.padding(top = 8.dp))
                                TextButton(onClick = { openSite() }) {
                                    Text(Strings.dlgOpenSite)
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { infoDlg = null }) { Text(Strings.dlgClose) }
                        },
                    )
                    InfoDlg.Privacy -> AlertDialog(
                        onDismissRequest = { infoDlg = null },
                        title = { Text(Strings.menuPrivacy) },
                        text = { Text(Strings.privacyText, style = MaterialTheme.typography.body2) },
                        confirmButton = {
                            TextButton(onClick = { infoDlg = null }) { Text(Strings.dlgClose) }
                        },
                    )
                    InfoDlg.Oss -> AlertDialog(
                        onDismissRequest = { infoDlg = null },
                        title = { Text(Strings.menuOss) },
                        text = { Text(Strings.ossCredits, style = MaterialTheme.typography.body2) },
                        confirmButton = {
                            TextButton(onClick = { infoDlg = null }) { Text(Strings.dlgClose) }
                        },
                    )
                }
            }
            // Диалог «Автор» (билд #38, замечание «б»): пусто — автор не
            // указывается (поле «meta.author» файла признаков опускается)
            if (authorDlg) {
                AlertDialog(
                    onDismissRequest = { authorDlg = false },
                    title = { Text(Strings.authorDlgTitle) },
                    text = {
                        Column {
                            Text(Strings.authorDlgText, style = MaterialTheme.typography.body2)
                            OutlinedTextField(
                                value = authorDlgText,
                                onValueChange = { authorDlgText = it },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                singleLine = true,
                            )
                        }
                    },
                    confirmButton = {
                        // Сохранится LaunchedEffect(author) — сразу после применения
                        TextButton(onClick = { author = authorDlgText.trim(); authorDlg = false }) { Text(Strings.dlgOk) }
                    },
                    dismissButton = {
                        TextButton(onClick = { authorDlg = false }) { Text(Strings.dlgCancel) }
                    },
                )
            }
            // Диалог «Гамма спектрограммы» (п.1 приёмки #48): 4 гаммы по
            // 6 опорных узлов; образец — та же палитра, что на «Спектре»
            // (с учётом инверсии дневной темы, п.2 — видно, что получится)
            if (gammaDlg) {
                AlertDialog(
                    onDismissRequest = { gammaDlg = false },
                    title = { Text(Strings.gammaTitle) },
                    text = {
                        Column {
                            Text(Strings.gammaHint, style = MaterialTheme.typography.body2,
                                color = MaterialTheme.colors.onSurface.copy(alpha = 0.6f))
                            for (g in Gamma.values()) {
                                val palette = remember(g, darkTheme) { gammaPalette(g, !darkTheme) }
                                Row(verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        gamma = g
                                        gammaDlg = false
                                    }) {
                                    RadioButton(selected = gamma == g, onClick = null)
                                    Text(g.title, style = MaterialTheme.typography.body2,
                                        modifier = Modifier.weight(1f))
                                    Canvas(Modifier.width(120.dp).height(12.dp)) {
                                        val step = size.width / 64f
                                        for (i in 0 until 64) {
                                            drawRect(Color(palette[i * 255 / 63]),
                                                topLeft = Offset(i * step, 0f),
                                                size = Size(step + 0.5f, size.height))
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { gammaDlg = false }) { Text(Strings.dlgClose) }
                    },
                )
            }
            // Вопрос «Сохранить?» (билд #56, п. «б» приёмки #55; этап 4б:
            // Compose-диалог вместо JOptionPane). «Сохранить» продолжает
            // отложенное действие только после успешной записи файла.
            if (askSave) {
                AlertDialog(
                    onDismissRequest = {
                        Log.d("rec", "диалог «Сохранить?»: закрыт")
                        askSave = false
                        askSaveNext = null
                    },
                    title = { Text(Strings.recUnsavedTitle) },
                    text = { Text(Strings.recUnsavedAsk) },
                    confirmButton = {
                        TextButton(onClick = {
                            Log.d("rec", "диалог «Сохранить?»: сохранить")
                            askSave = false
                            val next = askSaveNext
                            askSaveNext = null
                            saveRecording { next?.invoke() }
                        }) { Text(Strings.recUnsavedSave) }
                    },
                    dismissButton = {
                        Row {
                            TextButton(onClick = {
                                Log.d("rec", "диалог «Сохранить?»: не сохранять")
                                askSave = false
                                val next = askSaveNext
                                askSaveNext = null
                                next?.invoke()
                            }) { Text(Strings.recUnsavedSkip) }
                            TextButton(onClick = {
                                Log.d("rec", "диалог «Сохранить?»: отмена")
                                askSave = false
                                askSaveNext = null
                            }) { Text(Strings.recUnsavedCancel) }
                        }
                    },
                )
            }
            // Вопрос «Заменить?» (билд #57, п.2б приёмки #56) — ответ
            // забирает корутина сохранения через [overwriteAnswer].
            askOverwriteName?.let { name ->
                AlertDialog(
                    onDismissRequest = { overwriteAnswer?.complete(Overwrite.Cancel) },
                    title = { Text(Strings.recOverwriteTitle) },
                    text = { Text(Strings.recOverwriteAsk(name)) },
                    confirmButton = {
                        TextButton(onClick = { overwriteAnswer?.complete(Overwrite.Replace) }) {
                            Text(Strings.recOverwriteReplace)
                        }
                    },
                    dismissButton = {
                        Row {
                            TextButton(onClick = { overwriteAnswer?.complete(Overwrite.OtherName) }) {
                                Text(Strings.recOverwriteNewName)
                            }
                            TextButton(onClick = { overwriteAnswer?.complete(Overwrite.Cancel) }) {
                                Text(Strings.recOverwriteCancel)
                            }
                        }
                    },
                )
            }
        } // Box (content column + overlay menu)
        } // Surface (theme background)
    }
}

/** The bundled sound sample at [path] (a composeResources files/ entry). */
@OptIn(ExperimentalResourceApi::class)
private suspend fun readSampleBytes(path: String): ByteArray = Res.readBytes(path)

/** Play [midi] in the OS application associated with .mid (Desktop API /
 *  xdg-open): a temp file under ~/.v2m is written and opened. The file is
 *  overwritten on each call and never auto-deleted — an external app may
 *  still be reading it (no end-of-playback signal exists on this path).
 *  Returns null on success or an error text. */
private fun playExternally(midi: ByteArray): String? = try {
    val path = dataPath("v2m-listen.mid")
    Platform.storage.writeBytes(path, midi)
    Platform.external.open(path)?.let { Strings.playFailed(it) }
} catch (e: Exception) {
    Strings.playFailed(e.message)
}

/** Мини-SMF одного тона для клика по ноте (замечание 8): штатная
 *  длительность 1/8 с (при 120 BPM и делении 480 это 120 тиков),
 *  инструмент — как в экспорте ([program], 0..127 GM), громкость — [velocity].
 *  format 0, один трек: Tempo 500000 (120 BPM), Program change, NoteOn,
 *  NoteOff, EOT. Дельта первого события обязательна (0x00), иначе
 *  парсеры читают её как длину — см. midiWithMetaTrack (замечание 11).
 *  [cents] (билд #35) — микротон в % полутона: питч-бенд канала перед
 *  NoteOn (raw = 8192 + cents·40.96, ±8192 = ±2 полутона); 0 — без bend. */
fun noteToneMidi(pitch: Int, velocity: Int, program: Int, cents: Float = 0f): ByteArray {
    val p = pitch.coerceIn(0, 127)
    val v = velocity.coerceIn(1, 127)
    val pr = program.coerceIn(0, 127)
    val raw = (8192 + cents * 40.96f).roundToInt().coerceIn(0, 16383)
    val bend = if (cents == 0f) byteArrayOf() else
        byteArrayOf(0x00, 0xE0.toByte(), (raw and 0x7F).toByte(), ((raw shr 7) and 0x7F).toByte()) // канал 0
    val tail = byteArrayOf(
        0x00, 0x90.toByte(), p.toByte(), v.toByte(),
        0x78, 0x80.toByte(), p.toByte(), 0x00, // +120 ticks = 1/8 s
        0x00, 0xFF.toByte(), 0x2F.toByte(), 0x00, // end of track
    )
    val body = byteArrayOf(
        0x00, 0xFF.toByte(), 0x51, 0x03, 0x07, 0xA1.toByte(), 0x20, // tempo 500000 us = 120 BPM
        0x00, 0xC0.toByte(), pr.toByte(),
    ) + bend + tail
    val out = ByteBuilder(body.size + 22)
    out.appendAscii("MThd")
    out.appendI32BE(6) // header length = 6
    out.append(0); out.append(0) // format 0
    out.append(0); out.append(1) // 1 track
    out.append(1); out.append(0xE0) // division 480
    out.appendAscii("MTrk")
    out.appendI32BE(body.size)
    out.append(body)
    return out.toByteArray()
}

@Composable
private fun ParamSlider(label: String, value: Float, helpKey: String,
                        modifier: Modifier = Modifier, onChange: (Float) -> Unit) {
    val percent = (value.coerceIn(0f, 1f) * 100).roundToInt()
    Column(modifier) {
        ParamLabel("$label: $percent%", helpKey)
        Slider(percent.toFloat(), { p -> onChange(p / 100f) },
               valueRange = 0f..100f, modifier = Modifier.fillMaxWidth())
    }
}

/** Integer slider; [steps] makes the positions discrete (positions = steps + 2). */
@Composable
private fun ParamInt(label: String, value: Int, range: IntRange, helpKey: String,
                     modifier: Modifier = Modifier, steps: Int = 0,
                     onChange: (Int) -> Unit) {
    Column(modifier) {
        ParamLabel("$label: $value", helpKey)
        Slider(value.toFloat(), { onChange(it.toInt()) },
               valueRange = range.first.toFloat()..range.last.toFloat(),
               steps = steps, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun ParamCheck(label: String, checked: Boolean, helpKey: String, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        ParamLabel(label, helpKey)
    }
}

/** Frame-count params shown in milliseconds (the engine counts frames:
 *  1 frame = 256 samples @ 22050 Hz ≈ FRAME_MS ms). The slider runs in
 *  milliseconds but snaps to whole frames on change; [minMs]/[maxMs] bound
 *  both the slider and the converted frame value. Default [minMs] is the
 *  histogram resolution limit for the min note length — 9 frames ≈ 104 ms
 *  (замечание А.М.: от 99 мс); the tremolo call passes 5 frames ≈ 58 ms
 *  (от 50 мс) — see Preferences.kt. The label and the thumb always follow
 *  the actual [frames] parameter, so presets show true values. */
@Composable
private fun ParamMs(label: String, frames: Int, helpKey: String, onChange: (Int) -> Unit,
                    minMs: Float = MIN_NOTE_LEN_FRAMES * FRAME_MS,
                    maxMs: Float = 580f, maxFrames: Int = 50) {
    val minFrames = (minMs / FRAME_MS).roundToInt()
    val maxFramesOk = minOf(maxFrames, (maxMs / FRAME_MS).roundToInt())
    val msValue = (frames * FRAME_MS).coerceIn(minMs, maxMs)
    Column {
        ParamLabel("$label: ${msValue.roundToInt()} мс", helpKey)
        Slider(msValue, { v ->
            onChange((v / FRAME_MS).roundToInt().coerceIn(minFrames, maxFramesOk))
        }, valueRange = minMs..maxMs, modifier = Modifier.fillMaxWidth())
    }
}

/** Numeric slider with its own range (not a percent), integer display.
 *  [toValue]/[toPosition] map between the slider position and the stored
 *  value: the tempo slider runs 24..250 with the left edge meaning «Авто»
 *  (stored as 0 and displayed as 0) — no dead zone, no snapping. */
@Composable
private fun ParamRange(label: String, value: Float, range: ClosedFloatingPointRange<Float>, helpKey: String,
                       modifier: Modifier = Modifier, enabled: Boolean = true,
                       toValue: (Float) -> Float = { it },
                       toPosition: (Float) -> Float = { it },
                       onChange: (Float) -> Unit) {
    // Value-driven, как ParamSlider: внешние изменения (пресет) двигают
    // контроль сразу (замечание А.М. 2026-09-06).
    val raw = toPosition(value)
    Column(modifier) {
        ParamLabel("$label: ${toValue(raw).roundToInt()}", helpKey)
        Slider(raw, { onChange(toValue(it)) }, valueRange = range,
               enabled = enabled, modifier = Modifier.fillMaxWidth())
    }
}

/** Шумоподавитель (билд #50, п.7 приёмки #49): порог −80..0 дБ, левый край
 *  шкалы = выключен — ровно так же читает значение ядро (audio_effects.cpp:
 *  gate_db <= -80), отдельного флажка «включено» нет. */
@Composable
private fun ParamGate(label: String, db: Float, helpKey: String, onChange: (Float) -> Unit) {
    val v = db.coerceIn(CUT_OFF_GATE_DB, 0f)
    Column {
        ParamLabel("$label: ${if (v <= CUT_OFF_GATE_DB + 0.5f) Strings.fxOff else "${v.roundToInt()} дБ"}", helpKey)
        Slider(v, { onChange(it) }, valueRange = CUT_OFF_GATE_DB..0f, modifier = Modifier.fillMaxWidth())
    }
}

/** НЧ/ВЧ-срезы (билд #50, п.8 приёмки #49): два движка — левый НЧ-срез
 *  (high-pass), правый ВЧ-срез (low-pass). Шкала логарифмическая (октавы),
 *  крайние положения = «выкл» — та же семантика, что у ядра (<= 20 Гц и
 *  >= 10 кГц, см. audio_effects.cpp). */
@OptIn(ExperimentalMaterialApi::class) // RangeSlider
@Composable
private fun ParamCut(label: String, loHz: Float, hiHz: Float, helpKey: String,
                     onChange: (Float, Float) -> Unit) {
    val lo = cutFromPos(cutToPos(loHz))
    val hi = cutFromPos(cutToPos(hiHz))
    Column {
        ParamLabel("$label: ${cutText(lo)} … ${cutText(hi)}", helpKey)
        RangeSlider(
            value = cutToPos(lo)..cutToPos(hi),
            onValueChange = { r -> onChange(cutFromPos(r.start), cutFromPos(r.endInclusive)) },
            valueRange = 0f..1f, modifier = Modifier.fillMaxWidth())
    }
}

/** «Компрессор-Экспандер» (билд #50, п.9 приёмки #49; метка переименована
 *  билдом #51, п.1 приёмки #50): −100..+100 %, центр «0» = выключено;
 *  влево — аудио-компрессор, вправо — экспандер (движок: apply_exp_comp). */
@Composable
private fun ParamExpComp(label: String, value: Float, helpKey: String, onChange: (Float) -> Unit) {
    val v = value.coerceIn(-100f, 100f)
    val text = when {
        v < -0.5f -> "${v.roundToInt()}% (${Strings.expCompCompressor})"
        v > 0.5f -> "+${v.roundToInt()}% (${Strings.expCompExpander})"
        else -> Strings.fxOff
    }
    Column {
        ParamLabel("$label: $text", helpKey)
        Slider(v, { onChange(it) }, valueRange = -100f..100f, modifier = Modifier.fillMaxWidth())
    }
}

/** Границы «Обработки» — те же, что у ядра (audio_effects.cpp): порог
 *  шумоподавителя, границы срезов. Единое место определения для GUI
 *  (prefs клампят по этим же числам, Preferences.kt). */
private const val CUT_OFF_GATE_DB = -80f
private const val CUT_MIN_HZ = 20f
private const val CUT_MAX_HZ = 10000f

/** Положение движка среза (0..1, логарифмическая шкала) и обратно. */
private fun cutToPos(hz: Float): Float =
    (ln(hz.coerceIn(CUT_MIN_HZ, CUT_MAX_HZ) / CUT_MIN_HZ) / CUT_LN_RATIO).coerceIn(0f, 1f)

private fun cutFromPos(pos: Float): Float = CUT_MIN_HZ * exp(pos * CUT_LN_RATIO)

/** Показ среза: крайние положения — «выкл» (20 Гц и 10 кГц не фильтруют). */
private fun cutText(hz: Float): String = when {
    hz <= CUT_MIN_HZ + 0.5f || hz >= CUT_MAX_HZ - 50f -> Strings.fxOff
    hz < 1000f -> "${hz.roundToInt()} Гц"
    else -> "${fmt(hz / 1000f, 1)} кГц"
}

/** ln(10 кГц / 20 Гц) — ширина логарифмической шкалы срезов, октав. */
private val CUT_LN_RATIO = ln(CUT_MAX_HZ / CUT_MIN_HZ)

/** Choice from a fixed list via a small dropdown. */
@Composable
private fun ParamSelect(label: String, options: List<Pair<String, Int>>, value: Int, helpKey: String, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        ParamLabel("$label:", helpKey)
        TextButton(onClick = { open = true }) {
            Text(options.firstOrNull { it.second == value }?.first ?: "?", style = MaterialTheme.typography.body2)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (name, v) ->
                DropdownMenuItem(onClick = { onChange(v); open = false }) { Text(name, style = MaterialTheme.typography.body2) }
            }
        }
    }
}

/** Small square sound-preview button with a Material icon (metronome by the
 *  tempo slider, music note by the key selector), sitting to the right of
 *  its slider. Disabled in the «Авто» state of its control (2а/3а: no tempo
 *  or key chosen — nothing to play). The icon ([Icons]) is tinted by the
 *  theme's content color, so it stays visible in a dark theme too. */
@Composable
private fun SoundButton(icon: ImageVector, onClick: () -> Unit,
                        modifier: Modifier = Modifier, enabled: Boolean = true,
                        cd: String? = null) {
    val acc = if (cd != null) Modifier.semantics { contentDescription = cd } else Modifier
    TextButton(onClick = onClick, enabled = enabled,
        modifier = acc.then(modifier), contentPadding = PaddingValues(0.dp)) {
        Icon(icon, contentDescription = null)
    }
}

/** «Тональность»: discrete slider 0..24 (0 = Авто, then 12 major + 12
 *  minor); the name is shown above, the music-note button plays the tonica
 *  in the chosen key (3а: disabled at «Авто»). */
@Composable
private fun KeySelector(keySel: Int, onSelect: (Int) -> Unit, onPlayTriad: () -> Unit) {
    Column {
        ParamLabel(Strings.keySelLabel(Strings.KEY_SEL_NAMES[keySel.coerceIn(0, 24)]), "keySelect")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Slider(keySel.toFloat(), { onSelect(it.roundToInt()) },
                   valueRange = 0f..24f, steps = 23, modifier = Modifier.weight(1f))
            SoundButton(Icons.MusicNote, onPlayTriad,
                Modifier.size(36.dp), enabled = keySel > 0)
        }
    }
}

/** Инфо-диалоги пунктов меню (замечание А.М. 2026-09-06, 7). */
private enum class InfoDlg { About, Privacy, Oss }

/** Открыть страницу приложения в браузере ОС (пункт «О программе»).
 *  Билд #57 (п.1 приёмки #56): при отсутствии Desktop API — xdg-open;
 *  сбой — best-effort, пишется в журнал. */
private fun openSite() {
    Platform.external.open(Strings.dlgOpenSiteUrl)
        ?.let { Log.d("site", "открыть ${Strings.dlgOpenSiteUrl} не удалось: $it") }
}

/** Строка меню без чекбокса — пункт, открывающий инфо-диалог (7). */
@Composable
private fun MenuAction(label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.body2)
    }
}

/** Row of the sandwich menu: a checkbox (not clickable by itself — the
 *  whole row is) plus a text label; the row closes the menu via [onClick]. */
@Composable
private fun MenuCheck(label: String, checked: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, style = MaterialTheme.typography.body2)
    }
}

/** Compact inline field: no box, just an underline — keeps rows with several
 *  editable values visually light (final tempo/time signature). The text
 *  color is set explicitly: BasicTextField's default is black, invisible on
 *  the dark theme (замечание 9). [placeholder] (билд #46) — серая подсказка
 *  при пустом значении (у ряда файла: «нет файла»). */
@Composable
private fun InlineField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .drawBehind {
                val stroke = 1.dp.toPx()
                drawLine(Color.Gray, Offset(0f, size.height - stroke), Offset(size.width, size.height - stroke), stroke)
            }
            .padding(horizontal = 2.dp),
        singleLine = true,
        textStyle = MaterialTheme.typography.body2.copy(color = MaterialTheme.colors.onBackground),
        cursorBrush = SolidColor(MaterialTheme.colors.onBackground),
        decorationBox = { inner ->
            if (value.isEmpty() && placeholder != null) {
                Box {
                    // maxLines: при нехватке ширины подсказка не должна
                    // раздувать высоту поля построчным переносом (2026-11-27)
                    Text(placeholder, style = MaterialTheme.typography.body2, color = Color.Gray,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            } else inner()
        },
    )
}

/** Панель правки ноты под «Тонами» (билд #35, п.4): текст информации о
 *  ноте (имя с октавой + микротон «+32%»; у чистых микротон не указывается
 *  — centsText пуст) и кнопки [<][>][X]. Кнопки активны, когда нота
 *  выделена кликом по столбику ([selectedKey], постоянная рамка); [X] —
 *  «кнопка с памятью»: пока нота заглушена, она в нажатом виде (залитая),
 *  повторное нажатие возвращает длительность (А.М., п.4). Назначения
 *  кнопок — в contentDescription (строки editDownCd/editUpCd/editMuteCd). */
@Composable
private fun EditNotePanel(
    notes: List<MidiNote>,
    selectedKey: Long?,
    muted: Set<Long>,
    onDelta: (Int) -> Unit,
    onMute: () -> Unit,
) {
    val sel = selectedKey?.let { k -> notes.firstOrNull { noteKeyOf(it) == k } }
    val selMuted = sel != null && noteKeyOf(sel) in muted
    val info = if (sel == null) Strings.editNoSelection
    else Strings.editInfoCd(sel.name + sel.centsText)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(info, style = MaterialTheme.typography.body2, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { onDelta(-1) }, enabled = sel != null,
            modifier = Modifier.semantics { contentDescription = Strings.editDownCd }) { Text("<") }
        OutlinedButton(onClick = { onDelta(1) }, enabled = sel != null,
            modifier = Modifier.semantics { contentDescription = Strings.editUpCd }) { Text(">") }
        if (selMuted) {
            // Нажатое состояние защёлки [X]: нота заглушена (длительность 0)
            Button(onClick = onMute,
                modifier = Modifier.semantics { contentDescription = Strings.editMuteCd }) { Text("X") }
        } else {
            OutlinedButton(onClick = onMute, enabled = sel != null,
                modifier = Modifier.semantics { contentDescription = Strings.editMuteCd }) { Text("X") }
        }
    }
}

/** Фазы кнопки записи (Р14): Idle → Countdown → Recording (клик в обратную). */
enum class RecPhase { Idle, Countdown, Recording }

/** Ответ диалога «Заменить?» (этап 4б плана Android). */
enum class Overwrite { Replace, OtherName, Cancel }

/** Кнопка записи Р14: красный кружок. Отсчёт −0:01..−0:00 (2 с, билд #56) —
 *  в поле таймера справа (билд #40; клик во время отсчёта отменяет старт);
 *  при записи кружок мигает (клик — стоп). */
@Composable
private fun RecButton(phase: RecPhase, countdown: Int, onClick: () -> Unit, enabled: Boolean) {
    val blink = rememberInfiniteTransition()
        .animateFloat(1f, 0.25f, infiniteRepeatable(tween(400), RepeatMode.Reverse))
    val cd = when (phase) {
        RecPhase.Idle -> Strings.recCd
        // «через 0…» на последней секунде отсчёта — без числа (билд #56)
        RecPhase.Countdown -> if (countdown > 0) Strings.recCountdownCd(countdown) else Strings.recStartCd
        RecPhase.Recording -> Strings.recStopCd
    }
    Button(onClick = onClick, enabled = enabled,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        modifier = Modifier.height(CtrlHeight).semantics { contentDescription = cd }) {
        Box(Modifier.size(18.dp)
            .graphicsLayer { alpha = if (phase == RecPhase.Recording) blink.value else 1f }
            .background(Color(0xFFE53935), CircleShape))
    }
}

/** Высота органов управления ряда записи (билд #49, п.4 приёмки #48):
 *  [● запись], таймер и [▶] — одной высоты, ряд не «рвётся».
 *  Единое место определения. */
private val CtrlHeight = 38.dp

/** Поле таймера записи (билд #40): семисегментные цифры, формат «m:ss»,
 *  отрицательное время — с минусом («-0:03»). lit — яркость сегментов:
 *  1 = активно (отсчёт/запись), 0.3 = «покой» (длительность записи тускло).
 *  Высота — общая с кнопками ряда ([CtrlHeight], билд #49); ширина
 *  подобрана под неё: знак + «m» + «:» + «ss» = 4.05·cw, cw = 0.62·(H−8). */
@Composable
private fun SevenSegDisplay(text: String, lit: Float, modifier: Modifier = Modifier) {
    val bg = Color(0xFF14171B)
    Box(modifier.width(88.dp).height(CtrlHeight)
        .background(bg, RoundedCornerShape(4.dp)),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 4.dp)) {
            val hh = size.height
            val t = hh * 0.16f
            val cw = hh * 0.62f
            val contentW = 4.05f * cw // знак + минуты + «:» + секунды (2)
            val x0 = (size.width - contentW) / 2f
            val col = Color(0xFFE53935).copy(alpha = lit)
            val y0 = t / 2f
            val y1 = hh - t / 2f
            val ym = hh / 2f
            fun seg(line: (x1: Float, y1: Float, x2: Float, y2: Float) -> Unit, s: Char, ax: Float, bx: Float) = when (s) {
                'a' -> line(ax, y0, bx, y0); 'b' -> line(bx, y0, bx, ym)
                'c' -> line(bx, ym, bx, y1); 'd' -> line(ax, y1, bx, y1)
                'e' -> line(ax, ym, ax, y1); 'f' -> line(ax, y0, ax, ym)
                else -> line(ax, ym, bx, ym) // g
            }
            fun digit(d: Char, cx: Float) {
                val m = SEG7[d] ?: return
                val ax = cx + 0.18f * cw
                val bx = cx + 0.82f * cw
                for (s in m) seg({ a, b, c, d2 -> drawLine(col, Offset(a, b), Offset(c, d2),
                    strokeWidth = t, cap = StrokeCap.Round) }, s, ax, bx)
            }
            var rest = text
            if (rest.startsWith("-")) {
                // минус — в знаковой ячейке слева (место резервируется всегда,
                // цифры не прыгают при смене знака)
                val cx = x0
                drawLine(col, Offset(cx + 0.08f * cw, ym), Offset(cx + 0.47f * cw, ym),
                    strokeWidth = t, cap = StrokeCap.Round)
                rest = rest.substring(1)
            }
            if (rest.isNotEmpty()) digit(rest[0], x0 + 0.55f * cw) // минуты
            if (rest.length >= 2 && rest[1] == ':') {
                val xc = x0 + 1.55f * cw + 0.25f * cw
                drawCircle(col, t * 0.55f, Offset(xc, hh * 0.36f))
                drawCircle(col, t * 0.55f, Offset(xc, hh * 0.64f))
            }
            if (rest.length >= 3) digit(rest[2], x0 + 2.05f * cw) // секунды
            if (rest.length >= 4) digit(rest[3], x0 + 3.05f * cw)
        }
    }
}

/** Полоса уровня (билд #40): заливка слева по уровню (meterFill), цвет — по
 *  зоне (meterZoneColor); «молчание» (нет зоны) — полоса невидима, место
 *  резервируется всегда (макет не прыгает). Ширину задаёт вызывающий. */
@Composable
private fun LevelBar(level: Float, modifier: Modifier = Modifier) {
    val zone = meterZoneColor(level)
    Box(modifier.height(12.dp), contentAlignment = Alignment.CenterStart) {
        if (zone != null) {
            Box(Modifier.fillMaxHeight()
                .fillMaxWidth(meterFill(level))
                .background(zone, RoundedCornerShape(6.dp)))
        }
    }
}

/** Секунды → «m:ss» (0:00..1:00 — таймер записи, билд #40). */
private fun recClock(sec: Int): String = "${sec / 60}:${zeroPad(sec % 60, 2)}"

/** Маска сегментов семисегментных цифр (SevenSegDisplay, билд #40). */
private val SEG7 = mapOf(
    '0' to "abcdef", '1' to "bc", '2' to "abged", '3' to "abgcd", '4' to "fgbc",
    '5' to "afgcd", '6' to "afgedc", '7' to "abc", '8' to "abcdefg", '9' to "abcdfg",
)
