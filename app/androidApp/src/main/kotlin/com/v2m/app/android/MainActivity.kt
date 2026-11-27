package com.v2m.app.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.v2m.app.AndroidHost
import com.v2m.app.AndroidMime
import com.v2m.app.App
import com.v2m.app.AppData
import com.v2m.app.Log
import com.v2m.app.installAndroidPlatform
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android-приложение v2m (план docs/260921_android_plan.md, этапы 1–4).
 *  Площадка платформы ([AndroidHost] — выбор файлов SAF, внешние открытия,
 *  разрешение на запись) плюс общий экран: `setContent { App() }` — тот же
 *  интерфейс Compose, что и на desktop (этап 4в). `ComponentActivity` нужен
 *  ради `registerForActivityResult`. */
class MainActivity : ComponentActivity(), AndroidHost {

    override val context: Context get() = this

    /** Пункт ActionBar «☰»: инкремент открывает ☰-панель в общем App(). */
    private val menuRequest = mutableIntStateOf(0)

    // Ожидание ответа диалога SAF: контракт возвращает результат в колбэк,
    // а контракты :shared объявлены приостанавливающими.
    private var pendingOpen: CompletableDeferred<Uri?>? = null
    private var pendingCreate: CompletableDeferred<Uri?>? = null

    private val openLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pendingOpen?.complete(uri)
        pendingOpen = null
    }

    // Разрешение на запись (Р14): спрашивается при первом обращении к захвату
    private var pendingPermission: CompletableDeferred<Boolean>? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        pendingPermission?.complete(granted)
        pendingPermission = null
    }

    /** По launcher'у на каждый тип создания: контракт `CreateDocument`
     *  привязывает MIME к моменту регистрации (см. [AndroidMime.CREATE_MIMES]). */
    private val createLaunchers: Map<String, ActivityResultLauncher<String>> =
        AndroidMime.CREATE_MIMES.associateWith { mime ->
            registerForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
                pendingCreate?.complete(uri)
                pendingCreate = null
            }
        }

    override suspend fun pickOpen(mimes: List<String>, initialUri: String?): Uri? =
        withContext(Dispatchers.Main) {
            val result = CompletableDeferred<Uri?>()
            pendingOpen = result
            openLauncher.launch(mimes.toTypedArray())
            result.await()
        }

    override suspend fun pickCreate(mime: String, suggestedName: String): Uri? =
        withContext(Dispatchers.Main) {
            val launcher = createLaunchers[mime] ?: return@withContext null
            val result = CompletableDeferred<Uri?>()
            pendingCreate = result
            launcher.launch(suggestedName)
            result.await()
        }

    override suspend fun ensureRecordPermission(): Boolean {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            return true
        }
        return withContext(Dispatchers.Main) {
            val result = CompletableDeferred<Boolean>()
            pendingPermission = result
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            result.await()
        }
    }

    /** ☰ — в ActionBar, в одной строке с названием приложения (п. «в»
     *  дефектов 2026-11-14); панель рисует общий App(). */
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val item = menu.add(Menu.NONE, MENU_ITEM, Menu.NONE, getString(R.string.menu_button))
        item.setIcon(R.drawable.ic_menu)
        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        if (item.itemId == MENU_ITEM) {
            menuRequest.intValue++
            true
        } else {
            super.onOptionsItemSelected(item)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Порядок важен: каталог данных приложения (этап 3) — до первых
        // обращений к prefs и журналу; платформенный слой (этап 4) — до первого
        // кадра интерфейса; журнал — до `App()` (заголовок сессии первым).
        AppData.setDir(filesDir.absolutePath)
        installAndroidPlatform(this)
        Log.install() // журнал в filesDir/v2m-debug.log (см. Log.DEBUG)

        // Экран — общий код :shared (этап 4в): тот же App(), что на desktop.
        // ☰ — пунктом ActionBar; если ActionBar нет, остаётся экранная кнопка.
        val hasActionBar = actionBar != null
        // OQ-A02: с Android 15 (API 35) окно edge-to-edge принудительно —
        // контент рисуется под статус-баром и ActionBar. На более старых
        // версиях окно само учитывает системные полосы (вставки не нужны).
        val edgeToEdge = Build.VERSION.SDK_INT >= 35
        val actionBarPx = if (hasActionBar) actionBarSizePx() else 0
        setContent {
            val d = LocalDensity.current
            val view = LocalView.current
            // На Android 17 Compose сообщает safeDrawing уже с учётом ActionBar
            // (313 px = статус-бар 152 + ActionBar 161). На случай платформы, где
            // этого нет, высота ActionBar добирается вручную — итог одинаков:
            // контент начинается под ActionBar, без лишнего отступа (OQ-A02).
            val safeTop = WindowInsets.safeDrawing.getTop(d)
            val rootTop = ViewCompat.getRootWindowInsets(view)
                ?.getInsets(WindowInsetsCompat.Type.systemBars())?.top ?: 0
            val desiredTop = maxOf(safeTop, rootTop + actionBarPx)
            val extraTop = with(d) { (desiredTop - safeTop).coerceAtLeast(0).toDp() }
            App(
                menuRequest = menuRequest.intValue,
                showMenuButton = !hasActionBar,
                contentInsets = if (edgeToEdge) Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(top = extraTop)
                else Modifier,
            )
        }
    }

    /** Высота ActionBar из темы: на API 35+ контент рисуется под ней. */
    private fun actionBarSizePx(): Int {
        val value = TypedValue()
        return if (theme.resolveAttribute(android.R.attr.actionBarSize, value, true))
            TypedValue.complexToDimensionPixelSize(value.data, resources.displayMetrics)
        else 0
    }

    private companion object {
        /** id пункта ActionBar: меню не из ресурсов, значение произвольное. */
        const val MENU_ITEM = 1
    }
}
