package com.marinov.openfei.ui.main

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.behavior.HideBottomViewOnScrollBehavior
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigationrail.NavigationRailView
import com.marinov.openfei.BuildConfig
import com.marinov.openfei.R
import com.marinov.openfei.app.AppMode
import com.marinov.openfei.background.SyncScheduler
import com.marinov.openfei.data.DataInitializer
import com.marinov.openfei.login.AuthState
import com.marinov.openfei.login.CredentialsStore
import com.marinov.openfei.login.RustSession
import com.marinov.openfei.login.SessionManager
import com.marinov.openfei.login.SessionResult
import com.marinov.openfei.network.NetworkChecker
import com.marinov.openfei.ui.boletos.BoletosFragment
import com.marinov.openfei.ui.chat.ChatFragment
import com.marinov.openfei.ui.home.HomeFragment
import com.marinov.openfei.ui.horarios.HorariosAula
import com.marinov.openfei.ui.login.LoginActivity
import com.marinov.openfei.ui.more.MoreFragment
import com.marinov.openfei.ui.moodle.MoodleFragment
import com.marinov.openfei.ui.notas.NotasFragment
import com.marinov.openfei.ui.profile.ProfileFragment
import com.marinov.openfei.ui.provas.CalendarioProvas
import com.marinov.openfei.ui.provas.MateriadeProva
import com.marinov.openfei.ui.settings.SettingsActivity
import com.marinov.openfei.ui.webview.WebViewFragment
import com.marinov.openfei.update.AppUpdateDownloader
import com.marinov.openfei.update.UpdateChecker
import com.marinov.openfei.util.PermissionHelper
import com.marinov.openfei.util.WebViewHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    interface RefreshableFragment { fun onRefresh() }

    companion object {
        private const val TAG = "MainActivity"
        private const val KEY_CURRENT_FRAGMENT_ID = "current_fragment_id"
        private const val KEY_PENDING_DEST = "pending_deep_link_dest"
        private const val KEY_PENDING_CONV = "pending_deep_link_conv"
        private const val REQUEST_NOTIFICATION_PERMISSION = 101
        private const val UPDATE_PROMPT_PREFS = "update_prompt_prefs"
        private const val KEY_UPDATE_SKIP_COUNT = "update_skip_count"
        private const val KEY_LAST_SKIPPED_VERSION = "last_skipped_version"
        private const val MAX_UPDATE_SKIPS = 3

        private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private var loginAttempted = false

        private val REFRESHABLE_FRAGMENTS = setOf(
            R.id.navigation_notas, R.id.action_profile, R.id.option_boletos, R.id.action_chat
        )
    }

    private var currentFragment: Fragment? = null
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var bottomNavContainer: View
    private lateinit var navRail: NavigationRailView
    private lateinit var navRailContainer: View
    private lateinit var swipeRefreshLayout: androidx.swiperefreshlayout.widget.SwipeRefreshLayout
    private lateinit var updateDownloader: AppUpdateDownloader

    private var isLayoutReady = false
    private var currentFragmentId = View.NO_ID
    private var isUpdatingSelection = false
    private var isKeypadListenerAdded = false
    private var lastTabletMode: Boolean? = null

    private val updateScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var hasCheckedUpdateOnOpen = false

    /**
     * ★ Deep link (notificação/atalho) capturado no onCreate/onNewIntent e
     * consumido SOMENTE quando a UI está pronta. Sobrevive a recreate()
     * (renovação de sessão) e a intent que chega antes do primeiro layout.
     */
    private var pendingDestination: String? = null
    private var pendingConversationId = 0L

    private val isModoResponsavel: Boolean get() = AppMode.isResponsavelFinanceiro

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updateDownloader = AppUpdateDownloader(this, updateScope)

        if (!CredentialsStore.hasCredentials(this)) { launchLogin(false); return }
        if (!CredentialsStore.isLoggedIn(this) && !AuthState.isAuthBlocked(this)) {
            loginAttempted = true; attemptSilentLogin(); return
        }
        if (AuthState.isAuthBlocked(this)) { launchLogin(true); return }

        DataInitializer.init(applicationContext)
        WebViewHelper.ensureWebView(applicationContext)
        SyncScheduler.scheduleAll(this)

        setContentView(R.layout.activity_main)

        // ★ Captura o link ANTES de qualquer navegação (e restaura se houve recreate).
        pendingDestination = savedInstanceState?.getString(KEY_PENDING_DEST)
        pendingConversationId = savedInstanceState?.getLong(KEY_PENDING_CONV, 0L) ?: 0L
        captureDeepLink(intent)

        if (savedInstanceState != null) {
            currentFragmentId = savedInstanceState.getInt(KEY_CURRENT_FRAGMENT_ID, View.NO_ID)
            currentFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
        }

        swipeRefreshLayout = findViewById(R.id.swipeRefreshLayout)
        swipeRefreshLayout.setOnRefreshListener {
            if (isRefreshEnabled()) {
                (currentFragment as? RefreshableFragment)?.onRefresh()
                    ?: run { swipeRefreshLayout.isRefreshing = false }
            } else swipeRefreshLayout.isRefreshing = false
        }
        swipeRefreshLayout.setDistanceToTriggerSync(250)

        val toolbar: MaterialToolbar = findViewById(R.id.topAppBar)
        setSupportActionBar(toolbar)
        ViewCompat.setOnApplyWindowInsetsListener(toolbar) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.setPadding(v.paddingLeft, top, v.paddingRight, v.paddingBottom)
            insets
        }

        bottomNav = findViewById(R.id.bottom_navigation)
        bottomNavContainer = findViewById(R.id.bottom_nav_container)
        navRail = findViewById(R.id.navigation_rail)
        navRailContainer = findViewById(R.id.navigation_rail_container)

        ViewCompat.setOnApplyWindowInsetsListener(bottomNavContainer) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val lp = v.layoutParams as ViewGroup.MarginLayoutParams
            lp.bottomMargin = (20 * resources.displayMetrics.density).toInt() + bars.bottom
            v.layoutParams = lp
            insets
        }

        val rootView = findViewById<View>(R.id.main)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, 0, bars.right, 0)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        rootView.viewTreeObserver.addOnGlobalLayoutListener(object :
            ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (isLayoutReady) return
                rootView.viewTreeObserver.removeOnGlobalLayoutListener(this)
                isLayoutReady = true
                configureNavigationForDevice()
                // ★ O link tem prioridade e é consumido mesmo com savedInstanceState.
                if (!consumePendingDeepLink() && savedInstanceState == null) {
                    if (supportFragmentManager.findFragmentById(R.id.nav_host_fragment) == null) {
                        navigateToHome()
                    }
                }
            }
        })

        // ★ Com link pendente NÃO montamos a Home na frente (evita flash e
        //   evita que o check de sessão da Home roube a navegação).
        if (savedInstanceState == null && pendingDestination == null) {
            navigateToHome()
            checkForUpdateOnOpen()
        }
    }

    /** Extrai destination/conversation_id do intent e guarda como pendente. */
    private fun captureDeepLink(intent: Intent?) {
        val dest = intent?.getStringExtra("destination") ?: return
        intent.removeExtra("destination")
        val convId = intent.getLongExtra("conversation_id", 0L)
        intent.removeExtra("conversation_id")
        if (isModoResponsavel && dest != "boletos") return
        pendingDestination = dest
        pendingConversationId = convId
    }

    /** Navega para o link pendente. true = consumido. */
    private fun consumePendingDeepLink(): Boolean {
        val dest = pendingDestination ?: return false
        val convId = pendingConversationId
        pendingDestination = null
        pendingConversationId = 0L
        if (isFinishing || isDestroyed) return false
        when (dest) {
            "notas" -> openFragment(R.id.navigation_notas)
            "horarios" -> openFragment(R.id.option_horarios_aula)
            "provas" -> openFragment(R.id.option_calendario_provas)
            "boletos" -> openFragment(R.id.option_boletos)
            "chat" -> openChat(convId)
            else -> return false
        }
        return true
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isLayoutReady) return
        val anterior = lastTabletMode
        configureNavigationForDevice()
        updateMenuSelection(currentFragmentId)
        updateRefreshLayoutState()
        ViewCompat.requestApplyInsets(findViewById(R.id.main))
        val atual = lastTabletMode
        if (anterior != null && atual != null && anterior != atual) {
            aoMudarModoLayout(atual)
        }
    }

    /** detach + attach em transactions SEPARADAS → recria a view, preserva a instância. */
    private fun recriarViewDoFragmento(frag: Fragment) {
        if (!frag.isAdded || supportFragmentManager.isStateSaved) return
        runCatching {
            supportFragmentManager.beginTransaction().detach(frag).commitNowAllowingStateLoss()
            supportFragmentManager.beginTransaction().attach(frag).commitNowAllowingStateLoss()
        }.onFailure { Log.w(TAG, "Falha ao re-inflar fragmento na rotação", it) }
    }

    private fun aoMudarModoLayout(tabletAgora: Boolean) {
        val real = supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
            ?: currentFragment ?: return
        currentFragment = real
        when (real) {
            is MateriadeProva -> if (tabletAgora) {
                if (supportFragmentManager.backStackEntryCount > 0) {
                    supportFragmentManager.popBackStackImmediate()
                }
                val cal = supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                currentFragment = cal
                currentFragmentId = R.id.option_calendario_provas
                if (cal is CalendarioProvas) {
                    cal.reinflandoPorRotacao = true
                    recriarViewDoFragmento(cal)
                }
                updateMenuSelection(currentFragmentId)
                updateRefreshLayoutState()
            }
            is WebViewFragment -> Unit
            is BoletosFragment, is MoreFragment -> Unit
            is CalendarioProvas -> {
                currentFragmentId = R.id.option_calendario_provas
                real.reinflandoPorRotacao = true
                recriarViewDoFragmento(real)
                if (!tabletAgora) {
                    real.criarDetalheFullscreen()?.let { openCustomFragment(it) }
                }
                updateMenuSelection(currentFragmentId)
                updateRefreshLayoutState()
            }
            else -> recriarViewDoFragmento(real)
        }
    }

    fun fecharDetalheFullscreen() {
        if (isFinishing || isDestroyed) return
        if (supportFragmentManager.backStackEntryCount > 0) {
            supportFragmentManager.popBackStackImmediate()
        }
        currentFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
        currentFragmentId =
            if (currentFragment is CalendarioProvas) R.id.option_calendario_provas else View.NO_ID
        updateMenuSelection(currentFragmentId)
        updateRefreshLayoutState()
        showBottomNavigation()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        PermissionHelper.onPermissionResult(this, requestCode)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                ActivityCompat.requestPermissions(
                    this, arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQUEST_NOTIFICATION_PERMISSION
                )
            }
        }
    }

    suspend fun isOnline(): Boolean = withContext(Dispatchers.IO) { NetworkChecker.isOnline() }

    suspend fun checkConnectionAndSession(): String {
        val status = SessionManager.checkConnectionAndSession()
        if (status == SessionManager.STATUS_LOGIN_NEEDED && !isFinishing && !isDestroyed) {
            withContext(Dispatchers.Main) { launchLogin(true) }
        }
        return status
    }

    private fun attemptSilentLogin() {
        appScope.launch {
            val result = withContext(Dispatchers.IO) { RustSession.ensureFeiSession() }
            if (isFinishing || isDestroyed) return@launch
            when (result) {
                is SessionResult.Ok -> { CredentialsStore.setLoggedIn(this@MainActivity, true); recreate() }
                SessionResult.NoCredentials -> launchLogin(false)
                else -> { CredentialsStore.setLoggedIn(this@MainActivity, true); recreate() }
            }
        }
    }

    private fun launchLogin(fromSessionExpiry: Boolean) {
        if (isFinishing || isDestroyed) return
        if (fromSessionExpiry) {
            appScope.launch {
                SessionManager.invalidateLocalSession(clearData = false, markLoggedOut = true)
                openLoginScreen(true)
            }
        } else openLoginScreen(false)
    }

    private fun openLoginScreen(fromSessionExpiry: Boolean) {
        if (isFinishing || isDestroyed) return
        startActivity(Intent(this, LoginActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra(LoginActivity.EXTRA_FROM_SESSION_EXPIRY, fromSessionExpiry)
        })
        finish()
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing || isDestroyed || loginAttempted) return
        requestNotificationPermissionIfNeeded()
        if (isLayoutReady) {
            configureNavigationForDevice()
            invalidateOptionsMenu()
            // Link que chegou antes do primeiro layout (ou após recreate).
            consumePendingDeepLink()
        }
        lifecycleScope.launch { checkConnectionAndSession() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(KEY_CURRENT_FRAGMENT_ID, currentFragmentId)
        outState.putString(KEY_PENDING_DEST, pendingDestination)
        outState.putLong(KEY_PENDING_CONV, pendingConversationId)
        super.onSaveInstanceState(outState)
    }

    private fun isRefreshEnabled(): Boolean = when {
        currentFragmentId == View.NO_ID -> currentFragment is RefreshableFragment
        else -> REFRESHABLE_FRAGMENTS.contains(currentFragmentId)
    }

    private fun updateRefreshLayoutState() {
        swipeRefreshLayout.isEnabled = isRefreshEnabled()
        if (!isRefreshEnabled()) swipeRefreshLayout.isRefreshing = false
    }

    fun setRefreshing(refreshing: Boolean) {
        swipeRefreshLayout.isRefreshing = refreshing && isRefreshEnabled()
    }

    fun showBottomNavigation() {
        if (::bottomNavContainer.isInitialized && bottomNavContainer.isVisible) {
            val lp = bottomNavContainer.layoutParams as? CoordinatorLayout.LayoutParams
            @Suppress("UNCHECKED_CAST")
            (lp?.behavior as? HideBottomViewOnScrollBehavior<View>)?.slideUp(bottomNavContainer)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureDeepLink(intent)
        if (isLayoutReady) consumePendingDeepLink()
    }

    fun openFragment(fragmentId: Int) {
        if (isFinishing || isDestroyed) return
        swipeRefreshLayout.isRefreshing = false
        val fragment = when (fragmentId) {
            R.id.navigation_home -> HomeFragment()
            R.id.navigation_moodle -> MoodleFragment()
            R.id.option_calendario_provas -> CalendarioProvas()
            R.id.navigation_notas -> NotasFragment()
            R.id.option_horarios_aula -> HorariosAula()
            R.id.action_profile -> ProfileFragment()
            R.id.navigation_more -> MoreFragment()
            R.id.option_boletos -> BoletosFragment()
            R.id.action_chat -> ChatFragment.newInstance()
            else -> return
        }
        if (supportFragmentManager.backStackEntryCount > 0) {
            supportFragmentManager.popBackStackImmediate(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        }
        currentFragment = fragment
        currentFragmentId = fragmentId
        supportFragmentManager.beginTransaction().replace(R.id.nav_host_fragment, fragment).commit()
        updateMenuSelection(fragmentId)
        updateRefreshLayoutState()
        showBottomNavigation()
    }

    private fun updateMenuSelection(fragmentId: Int) {
        if (isUpdatingSelection || isModoResponsavel || fragmentId == R.id.action_chat) return
        isUpdatingSelection = true
        runOnUiThread {
            try {
                if (resources.getBoolean(R.bool.isTablet)) {
                    if (navRail.selectedItemId != fragmentId) navRail.selectedItemId = fragmentId
                } else {
                    if (bottomNav.selectedItemId != fragmentId) bottomNav.selectedItemId = fragmentId
                }
            } finally { isUpdatingSelection = false }
        }
    }

    private fun configureNavigationForDevice() {
        val isTablet = resources.getBoolean(R.bool.isTablet)
        lastTabletMode = isTablet
        if (isModoResponsavel) {
            navRailContainer.visibility = View.GONE
            bottomNavContainer.visibility = View.GONE
            return
        }
        if (isTablet) {
            bottomNavContainer.visibility = View.GONE
            navRailContainer.visibility = View.VISIBLE
            navRail.setOnItemSelectedListener { item ->
                if (!isUpdatingSelection) openFragment(item.itemId); true
            }
        } else {
            navRailContainer.visibility = View.GONE
            bottomNavContainer.visibility = View.VISIBLE
            bottomNav.setOnItemSelectedListener { item ->
                if (!isUpdatingSelection) openFragment(item.itemId); true
            }
            if (!isKeypadListenerAdded) {
                val rootView: View = findViewById(R.id.main)
                rootView.viewTreeObserver.addOnGlobalLayoutListener {
                    if (isModoResponsavel) return@addOnGlobalLayoutListener
                    if (resources.getBoolean(R.bool.isTablet)) return@addOnGlobalLayoutListener
                    // No chat a barra é controlada pelo host: não mexer aqui.
                    if (currentFragmentId == R.id.action_chat) return@addOnGlobalLayoutListener
                    val r = Rect()
                    rootView.getWindowVisibleDisplayFrame(r)
                    val screenHeight = rootView.rootView.height
                    val keypadHeight = screenHeight - r.bottom
                    bottomNavContainer.visibility =
                        if (keypadHeight > screenHeight * 0.15) View.GONE else View.VISIBLE
                }
                isKeypadListenerAdded = true
            }
        }
    }

    fun openCustomFragment(fragment: Fragment) {
        swipeRefreshLayout.isRefreshing = false
        currentFragment = fragment
        currentFragmentId = View.NO_ID
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out)
            .replace(R.id.nav_host_fragment, fragment)
            .addToBackStack(null)
            .commit()
        updateMenuSelection(View.NO_ID)
        updateRefreshLayoutState()
        showBottomNavigation()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.top_app_bar_menu, menu)
        menu.findItem(R.id.action_chat)?.isVisible = !isModoResponsavel
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_settings -> { startActivity(Intent(this, SettingsActivity::class.java)); true }
        R.id.action_profile -> { openFragment(R.id.action_profile); true }
        R.id.action_chat -> { openChat(); true }
        else -> super.onOptionsItemSelected(item)
    }

    /**
     * ★ Abre o chat. Com [conversationId] > 0 (notificação), abre DIRETO a thread.
     * Se o chat já está na tela, delega ao host — sem recriar fragmento/ViewModel.
     * A barra inferior NÃO é mostrada aqui: o host a mantém oculta.
     */
    fun openChat(conversationId: Long = 0L) {
        if (isModoResponsavel || isFinishing || isDestroyed) return
        swipeRefreshLayout.isRefreshing = false

        val existente = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? ChatFragment
        if (existente != null && currentFragmentId == R.id.action_chat) {
            if (conversationId > 0L) existente.abrirConversaDireta(conversationId)
            return
        }

        val fragment = ChatFragment.newInstance(conversationId)
        if (supportFragmentManager.backStackEntryCount > 0) {
            supportFragmentManager.popBackStackImmediate(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        }
        currentFragment = fragment
        currentFragmentId = R.id.action_chat
        supportFragmentManager.beginTransaction()
            .replace(R.id.nav_host_fragment, fragment)
            .commit()
        updateRefreshLayoutState()
    }

    fun navigateToHome() {
        if (isModoResponsavel) openFragment(R.id.option_boletos)
        else {
            openFragment(R.id.navigation_home)
            if (::bottomNavContainer.isInitialized)
                bottomNavContainer.postDelayed({ showBottomNavigation() }, 100)
        }
    }

    private fun checkForUpdateOnOpen() {
        if (hasCheckedUpdateOnOpen || isFinishing || isDestroyed) return
        hasCheckedUpdateOnOpen = true
        lifecycleScope.launch {
            if (!isOnline()) return@launch
            UpdateChecker.checkForUpdate(this@MainActivity, true, object : UpdateChecker.UpdateListener {
                override fun onUpdateAvailable(url: String, version: String, releaseNotes: String) {
                    runOnUiThread { if (!isFinishing && !isDestroyed) showUpdatePrePrompt(url, version, releaseNotes) }
                }
                override fun onUpToDate() { runOnUiThread { if (!isFinishing && !isDestroyed) resetUpdateSkipCount() } }
                override fun onError(message: String) { Log.w(TAG, "UpdateChecker onError: $message") }
            })
        }
    }

    private fun showUpdatePrePrompt(apkUrl: String, version: String, releaseNotes: String) {
        if (isFinishing || isDestroyed) return
        val forced = getUpdateSkipCount(version) >= MAX_UPDATE_SKIPS
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.update_available_title))
            .setMessage(getString(R.string.update_available_message))
            .setCancelable(false)
            .setPositiveButton(getString(R.string.sim)) { _, _ -> showUpdateReleasePrompt(apkUrl, version, releaseNotes, forced) }
        if (forced) builder.setNegativeButton(getString(R.string.nao), null)
        else builder.setNegativeButton(getString(R.string.nao)) { _, _ -> registerUpdateSkip(version) }
        val dialog = builder.create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            if (forced) dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
                isEnabled = false; isClickable = false; alpha = 0.4f
            }
        }
        dialog.show()
    }

    private fun showUpdateReleasePrompt(apkUrl: String, version: String, releaseNotes: String, forced: Boolean) {
        if (isFinishing || isDestroyed) return
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.settings_update_titulo, version))
            .setMessage(getString(R.string.settings_update_mensagem, releaseNotes))
            .setCancelable(false)
            .setPositiveButton(getString(R.string.sim)) { _, _ -> updateDownloader.startDownload(apkUrl, forced) }
            .setNegativeButton(getString(R.string.nao), null)
        val dialog = builder.create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            if (forced) dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
                isEnabled = false; isClickable = false; alpha = 0.4f
            }
        }
        dialog.show()
    }

    private fun getUpdateSkipCount(latestVersion: String): Int {
        val prefs = getSharedPreferences(UPDATE_PROMPT_PREFS, MODE_PRIVATE)
        val skipped = prefs.getString(KEY_LAST_SKIPPED_VERSION, "")
        if (skipped.isNullOrEmpty() || skipped != latestVersion) return 0
        if (UpdateChecker.isVersionGreater(BuildConfig.VERSION_NAME, skipped)) return 0
        return prefs.getInt(KEY_UPDATE_SKIP_COUNT, 0)
    }

    private fun registerUpdateSkip(version: String) {
        val prefs = getSharedPreferences(UPDATE_PROMPT_PREFS, MODE_PRIVATE)
        val count = getUpdateSkipCount(version)
        if (count >= MAX_UPDATE_SKIPS) return
        prefs.edit { putInt(KEY_UPDATE_SKIP_COUNT, count + 1); putString(KEY_LAST_SKIPPED_VERSION, version) }
    }

    private fun resetUpdateSkipCount() {
        getSharedPreferences(UPDATE_PROMPT_PREFS, MODE_PRIVATE).edit {
            putInt(KEY_UPDATE_SKIP_COUNT, 0); putString(KEY_LAST_SKIPPED_VERSION, "")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        updateScope.cancel()
        if (::updateDownloader.isInitialized) updateDownloader.destroy()
        appScope.cancel()
    }
}