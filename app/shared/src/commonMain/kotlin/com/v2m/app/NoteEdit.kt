package com.v2m.app


/** Правка высоты одной ноты SMF-файла (редактор «Тоны», билд #35):
 *  события NoteOn/NoteOff [pitch] канала [channel] с тиками в
 *  [startTick..endTick] сдвигаются на [deltaPitch] полутонов, а
 *  питч-бенды канала в тиках [startTick, endTick) убираются —
 *  микротон ноты сбрасывается (А.М. 2026-09-06: первое же нажатие [<]/[>]
 *  на микротон-ноте даёт чистый тон: [<] на C+32% — deltaPitch 0,
 *  [>] — deltaPitch +1; у чистых нот оба шага хроматические).
 *
 *  2026-11-28: на note-on явно ставится центр bend (0x2000), а после конца
 *  ноты восстанавливается прежнее значение потока. Раньше bend-события
 *  просто выбрасывались, и нота наследовала bend предыдущего материала
 *  (на устройстве: A3+27% → A3+100%), после чего [<] переставал реагировать.
 *
 *  Возвращает исходный массив, если событий ноты нет (правок не было) —
 *  тогда App не создаёт новую версию. Тики — абсолютные в пределах трека,
 *  как ключи слоёв muted/выделения; для формата 1 с нотами не в первом
 *  треке возможны расхождения (!ai). */
fun retuneNoteMidi(
    midi: ByteArray,
    startTick: Long,
    endTick: Long,
    pitch: Int,
    channel: Int,
    deltaPitch: Int,
): ByteArray {
    if (midi.size < 14 || midi[0] != 'M'.code.toByte() || midi[1] != 'T'.code.toByte() ||
        midi[2] != 'h'.code.toByte() || midi[3] != 'd'.code.toByte()) return midi
    val hlen = ((midi[4].toInt() and 0xFF) shl 24) or ((midi[5].toInt() and 0xFF) shl 16) or
        ((midi[6].toInt() and 0xFF) shl 8) or (midi[7].toInt() and 0xFF)
    if (hlen < 6 || 8 + hlen > midi.size) return midi
    val ntrks = ((midi[10].toInt() and 0xFF) shl 8) or (midi[11].toInt() and 0xFF)
    if (ntrks == 0) return midi

    val out = ByteBuilder()
    out.append(midi, 0, 8 + hlen) // header unchanged
    // semantic: правка меняет звучание (сдвиг высоты или реальное удаление
    // бенда); вставка центра на чистую ноту изменением не считается
    var semantic = false

    var p = 8 + hlen
    for (t in 0 until ntrks) {
        if (p + 8 > midi.size) return midi
        if (midi[p] != 'M'.code.toByte() || midi[p + 1] != 'T'.code.toByte() ||
            midi[p + 2] != 'r'.code.toByte() || midi[p + 3] != 'k'.code.toByte()) return midi
        val tlen = ((midi[p + 4].toInt() and 0xFF) shl 24) or ((midi[p + 5].toInt() and 0xFF) shl 16) or
            ((midi[p + 6].toInt() and 0xFF) shl 8) or (midi[p + 7].toInt() and 0xFF)
        p += 8
        val end = p + tlen
        if (end > midi.size) return midi
        val body = ByteBuilder()
        var tick = 0L
        var writtenTick = 0L // тик последнего записанного события (дельта — tick − writtenTick)
        var running = 0
        // Правка микротона (2026-11-28): состояние bend каналов в исходном
        // потоке и восстанавливаемое значение после ноты.
        val bendNow = IntArray(16) { 8192 }
        var centerInserted = false
        var restorePending = false
        var restoreVal = 8192
        var lastDropped = -1
        while (p < end) {
            val deltaStart = p
            while (p < end && (midi[p].toInt() and 0x80) != 0) p++
            if (p >= end) break
            p++ // last delta byte
            val delta = readVlq(midi, deltaStart)
            tick += delta
            // Восстановление bend до первого события на endTick или позже:
            // после конца ноты поток получает свою прежнюю кривую.
            if (restorePending && tick >= endTick) {
                writeVlq(body, (endTick - writtenTick).toInt())
                writtenTick = endTick
                val rv = if (lastDropped >= 0) lastDropped else restoreVal
                body.append(0xE0 or channel)
                body.append(rv and 0x7F)
                body.append((rv shr 7) and 0x7F)
                restorePending = false
            }
            var st = midi[p].toInt() and 0xFF
            val stPos = p
            if (st and 0x80 == 0) {
                if (running == 0) break
                st = running // data byte reused as status
            } else {
                running = st
                p++
            }
            val dataStart = p
            val type = st and 0xF0
            val chan = st and 0x0F
            var drop = false
            var note0 = 0
            var note1 = 0
            var noteChanged = false // the note event was rewritten (full status + data)
            var targetOn = false // note-on выделенной ноты: после него ставим центр bend
            when (type) {
                0x80, 0x90 -> {
                    var note = midi[p].toInt() and 0xFF
                    val vel = midi[p + 1].toInt() and 0xFF
                    if (type == 0x90 && vel > 0 && chan == channel && note == pitch &&
                        tick == startTick && !centerInserted) {
                        targetOn = true
                        restoreVal = bendNow[chan]
                        restorePending = true
                    }
                    if (chan == channel && note == pitch && tick in startTick..endTick) {
                        val shifted = (note + deltaPitch).coerceIn(0, 127)
                        if (shifted != note) {
                            note = shifted
                            semantic = true
                            noteChanged = true
                            note0 = note
                            note1 = vel
                        }
                    }
                    p += 2
                }
                0xE0 -> {
                    // bend в интервале ноты убирается (микротон сбрасывается);
                    // bend на endTick относится уже к следующей ноте и сохраняется
                    val bend = (midi[p].toInt() and 0x7F) or
                        ((midi[p + 1].toInt() and 0x7F) shl 7)
                    bendNow[chan] = bend
                    if (chan == channel && tick >= startTick && tick < endTick) {
                        drop = true
                        semantic = true
                        lastDropped = bend
                    }
                    p += 2
                }
                0xA0, 0xB0 -> p += 2
                0xC0, 0xD0 -> p += 1
                0xF0 -> {
                    if (st == 0xFF) p++ // meta type byte
                    var ml = 0
                    while (p < end && (midi[p].toInt() and 0x80) != 0) {
                        ml = (ml shl 7) or (midi[p].toInt() and 0x7F)
                        p++
                    }
                    if (p >= end) break
                    ml = (ml shl 7) or (midi[p].toInt() and 0x7F)
                    p++
                    p += ml
                }
                else -> {} // 0xF1..0xF6 system messages: no data
            }
            if (p > end) break
            if (!drop) {
                writeVlq(body, (tick - writtenTick).toInt())
                writtenTick = tick
                when {
                    noteChanged -> { body.append(st); body.append(note0); body.append(note1) }
                    stPos == dataStart -> { // running status: re-insert the full status
                        body.append(st)
                        body.append(midi, dataStart, p - dataStart)
                    }
                    else -> body.append(midi, stPos, p - stPos)
                }
                if (targetOn) {
                    // Центр bend (0x2000) сразу после note-on: участок ноты
                    // звучит чисто независимо от прежнего состояния канала.
                    writeVlq(body, 0)
                    body.append(0xE0 or channel)
                    body.append(0x00)
                    body.append(0x40)
                    centerInserted = true
                }
            }
        }
        // Трек кончился раньше endTick — вернуть bend на endTick.
        if (restorePending) {
            writeVlq(body, (endTick - writtenTick).coerceAtLeast(0).toInt())
            writtenTick = endTick
            val rv = if (lastDropped >= 0) lastDropped else restoreVal
            body.append(0xE0 or channel)
            body.append(rv and 0x7F)
            body.append((rv shr 7) and 0x7F)
            restorePending = false
        }
        // Микротон был активен уже на входе в ноту (bend до startTick):
        // для очистки достаточно вставленного центра.
        if (centerInserted && restoreVal != 8192) semantic = true
        writeVlq(body, 0) // delta-time before end-of-track
        body.append(0xFF); body.append(0x2F); body.append(0x00)
        out.append('M'.code); out.append('T'.code); out.append('r'.code); out.append('k'.code)
        val len = body.size
        out.append((len shr 24) and 0xFF); out.append((len shr 16) and 0xFF)
        out.append((len shr 8) and 0xFF); out.append(len and 0xFF)
        out.append(body.toByteArray())
        p = end
    }
    return if (semantic) out.toByteArray() else midi
}

/** Variable-length quantity at [from]; the caller guarantees a valid event. */
private fun readVlq(b: ByteArray, from: Int): Int {
    var i = from
    var v = 0
    while (true) {
        val x = b[i].toInt() and 0xFF
        v = (v shl 7) or (x and 0x7F)
        i++
        if (x and 0x80 == 0) return v
    }
}

private fun writeVlq(out: ByteBuilder, v0: Int) {
    var v = v0
    val bytes = IntArray(4)
    var i = 3
    bytes[i] = v and 0x7F
    v = v ushr 7
    while (v > 0) {
        i--
        bytes[i] = (v and 0x7F) or 0x80
        v = v ushr 7
    }
    for (k in i until 4) out.append(bytes[k])
}
