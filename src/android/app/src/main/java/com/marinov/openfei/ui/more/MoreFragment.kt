package com.marinov.openfei.ui.more

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.marinov.openfei.R
import com.marinov.openfei.data.Perfil
import com.marinov.openfei.data.PerfilRepository
import com.marinov.openfei.login.SessionManager
import com.marinov.openfei.ui.boletos.BoletosFragment
import com.marinov.openfei.ui.main.MainActivity
import com.marinov.openfei.ui.profile.ProfileFragment
import com.marinov.openfei.ui.webview.WebViewActivity
import com.marinov.openfei.ui.webview.WebViewFragment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

class MoreFragment : Fragment(), MainActivity.RefreshableFragment {

    private companion object {
        /**
         * ★ Escopo de aplicação do refetch silencioso: não morre com a view,
         * então o cache continua sendo atualizado mesmo se o usuário sair
         * da tela no meio do fetch. Nada aqui toca em UI diretamente.
         */
        val refetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Evita dois refetches simultâneos (entre instâncias/rotações). */
        @Volatile
        var refetchEmAndamento = false

        /** Evita rajadas de refetch em rotações/entradas rápidas. */
        @Volatile
        var ultimoRefetchAt = 0L

        const val REFETCH_COOLDOWN_MS = 30_000L
    }

    private lateinit var ivProfilePhoto: ImageView
    private lateinit var tvStudentName: TextView
    private lateinit var tvStudentRegistration: TextView
    private lateinit var tvStudentClass: TextView
    private lateinit var tvStudentNumber: TextView
    private lateinit var btnReloadProfile: ImageView
    private lateinit var profileProgress: CircularProgressIndicator

    private var perfilAtual: Perfil? = null
    private var isRefreshing = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View? = inflater.inflate(R.layout.fragment_more, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? MainActivity)?.showBottomNavigation()
        initViews(view)
        setupClickListeners(view)

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (parentFragmentManager.backStackEntryCount > 0) {
                        parentFragmentManager.popBackStack()
                    } else {
                        (activity as? MainActivity)?.navigateToHome()
                    }
                }
            }
        )

        // ★ Cache-first: monta o header na hora com o que já temos e
        //   dispara o refetch ESCONDIDO (sem spinner / sem sumir o botão).
        val p = perfilAtual
        if (p != null && p.temDados()) {
            updateProfileViews(p)
            esconderLoadingPerfil()
            refetchSilencioso()
        } else {
            loadProfile()
        }
    }

    override fun onRefresh() {
        // Pull-to-refresh é ação explícita do usuário: mantém o feedback do swipe.
        isRefreshing = true
        loadProfile(manual = true)
    }

    private fun stopRefreshing() {
        if (isRefreshing) {
            (activity as? MainActivity)?.setRefreshing(false)
            isRefreshing = false
        }
    }

    private fun initViews(view: View) {
        ivProfilePhoto = view.findViewById(R.id.iv_profile_photo)
        tvStudentName = view.findViewById(R.id.tv_student_name)
        tvStudentRegistration = view.findViewById(R.id.tv_student_registration)
        tvStudentClass = view.findViewById(R.id.tv_student_class)
        tvStudentNumber = view.findViewById(R.id.tv_student_number)
        btnReloadProfile = view.findViewById(R.id.btn_reload_profile)
        profileProgress = view.findViewById(R.id.profile_progress)
        ivProfilePhoto.setImageResource(R.drawable.ic_person)
    }

    private fun setupClickListeners(view: View) {
        view.findViewById<View>(R.id.option_faltas).setOnClickListener {
            openLink("https://interage.fei.org.br/secureserver/portal/graduacao/secretaria/consultas/faltas")
        }
        view.findViewById<View>(R.id.option_mudanca_horario).setOnClickListener {
            openLink("https://interage.fei.org.br/secureserver/portal/graduacao/secretaria/guiche-online/mudanca-de-horario")
        }
        view.findViewById<View>(R.id.option_escolha_area).setOnClickListener {
            openLink("https://interage.fei.org.br/secureserver/portal/graduacao/secretaria/guiche-online/escolha-de-area-e-enfase")
        }
        view.findViewById<View>(R.id.option_dados_pessoais).setOnClickListener {
            openLink("https://interage.fei.org.br/secureserver/portal/graduacao/secretaria/dados-pessoais")
        }
        view.findViewById<View>(R.id.option_alterar_senha).setOnClickListener {
            openLink("https://interage.fei.org.br/secureserver/portal/graduacao/cgi/conta/senha")
        }
        view.findViewById<View>(R.id.option_boletos).setOnClickListener {
            (activity as? MainActivity)?.openCustomFragment(BoletosFragment())
        }
        view.findViewById<View>(R.id.option_persenca).setOnClickListener {
            openLink("https://interage.fei.org.br/secureserver/portal/graduacao/sala-dos-professores/aulas/presenca")
        }
        view.findViewById<View>(R.id.option_solicitacao_documentos).setOnClickListener {
            openLink("https://interage.fei.org.br/secureserver/portal/graduacao/secretaria/guiche-online/solicitacao-de-documentos")
        }
        view.findViewById<View>(R.id.option_atividades_complementares).setOnClickListener {
            openLink("https://interage.fei.org.br/secureserver/portal/graduacao/sala-dos-professores/atividades-complementares")
        }
        view.findViewById<View>(R.id.option_curso_de_ferias).setOnClickListener {
            openLink("https://interage.fei.org.br/secureserver/portal/graduacao/eventos/temporarios-e-sazonais/cursos-de-ferias")
        }
        view.findViewById<View>(R.id.option_site_completo).setOnClickListener {
            openLink("https://interage.fei.org.br/secureserver/portal/graduacao/home")
        }
        btnReloadProfile.setOnClickListener {
            (activity as? MainActivity)?.openCustomFragment(ProfileFragment())
        }
    }

    private fun openLink(url: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                (activity as? MainActivity)?.setRefreshing(true)
                if (url == "https://interage.fei.org.br/secureserver/portal/graduacao/home") {
                    WebViewActivity.start(requireContext(), url)
                } else {
                    val webViewFragment = WebViewFragment().apply {
                        arguments = WebViewFragment.createArgs(url)
                    }
                    (activity as? MainActivity)?.openCustomFragment(webViewFragment)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                (activity as? MainActivity)?.setRefreshing(false)
            }
        }
    }

    /**
     * ★ Cache-first:
     *  1) lê o cache em IO e monta o header IMEDIATAMENTE;
     *  2) se já há algo na tela → refetch ESCONDIDO (sem loading);
     *  3) só mostra spinner quando não há nada para exibir, ou no refresh manual.
     */
    private fun loadProfile(manual: Boolean = false) {
        viewLifecycleOwner.lifecycleScope.launch {
            val cached = withContext(Dispatchers.IO) { PerfilRepository.obterPerfilCache() }
            if (!isAdded) return@launch

            if (cached != null && cached.temDados()) {
                perfilAtual = cached
                updateProfileViews(cached)
                esconderLoadingPerfil()
            } else {
                val emMemoria = perfilAtual
                if (emMemoria != null && emMemoria.temDados()) {
                    updateProfileViews(emMemoria)
                    esconderLoadingPerfil()
                } else {
                    exibirLoadingPerfil()
                }
            }

            val temAlgoNaTela = perfilAtual?.temDados() == true

            when {
                manual -> fetchVisivel()             // usuário pediu: feedback do swipe
                temAlgoNaTela -> refetchSilencioso() // ★ escondido, atualiza depois
                else -> fetchVisivel()               // primeira carga, nada pra mostrar
            }
        }
    }

    /**
     * ★ Refetch em segundo plano, imperceptível:
     *  - roda no escopo de aplicação em IO (sobrevive à view);
     *  - NÃO mostra spinner, NÃO esconde o botão de info, NÃO mexe no swipe;
     *  - não abre login nem mostra erro (falha = mantém o cache calado);
     *  - ao terminar, atualiza a tela SOMENTE se a view ainda estiver viva
     *    e o perfil tiver realmente mudado.
     *
     * WeakReference evita retener o fragmento caso ele seja destruído
     * enquanto o fetch ainda está em andamento.
     */
    private fun refetchSilencioso() {
        if (refetchEmAndamento) return
        val agora = System.currentTimeMillis()
        if (agora - ultimoRefetchAt < REFETCH_COOLDOWN_MS) return
        if (context == null) return

        refetchEmAndamento = true
        ultimoRefetchAt = agora
        val self = WeakReference(this)

        refetchScope.launch {
            try {
                // Sonda de rede + sessão FEI, tudo em IO.
                if (SessionManager.checkConnectionAndSession() != SessionManager.STATUS_ONLINE_OK) {
                    return@launch
                }
                // O repositório já grava o cache quando o perfil vem válido.
                val novo = PerfilRepository.obterPerfilOnlineOrNull() ?: return@launch
                if (!novo.temDados()) return@launch

                withContext(Dispatchers.Main) { self.get()?.aplicarPerfilSeVivo(novo) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Silêncio total: cache permanece na tela.
            } finally {
                refetchEmAndamento = false
            }
        }
    }

    /** ★ Aplica o resultado do refetch na tela, sem nenhum indicador. */
    private fun aplicarPerfilSeVivo(novo: Perfil) {
        if (!isAdded || view == null) return
        if (novo == perfilAtual) return
        perfilAtual = novo
        updateProfileViews(novo)
        esconderLoadingPerfil()
    }

    /**
     * Fetch "visível": usado só na primeira carga (nada na tela) e no
     * pull-to-refresh. Mesmo aqui, um perfil já exibido nunca é rebaixado
     * a placeholder por falha de rede ou resposta vazia.
     */
    private suspend fun fetchVisivel() {
        val mainActivity = activity as? MainActivity
        try {
            if (mainActivity == null) {
                if (perfilAtual?.temDados() != true) exibirPerfilVazio()
                return
            }
            when (mainActivity.checkConnectionAndSession()) {
                SessionManager.STATUS_ONLINE_OK -> {
                    val novo = PerfilRepository.obterPerfilOnlineOrNull()
                    if (!isAdded) return
                    if (novo != null && novo.temDados()) {
                        if (novo != perfilAtual) {
                            perfilAtual = novo
                            updateProfileViews(novo)
                        }
                    } else if (perfilAtual?.temDados() != true) {
                        exibirPerfilVazio()
                    }
                }
                else -> {
                    if (perfilAtual?.temDados() != true) exibirPerfilVazio()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (isAdded && perfilAtual?.temDados() != true) exibirPerfilVazio()
        } finally {
            if (isAdded) esconderLoadingPerfil()
            stopRefreshing()
        }
    }

    private fun updateProfileViews(perfil: Perfil) {
        if (!isAdded) return
        tvStudentName.text = perfil.nome.ifBlank { getString(R.string.perfil_sem_dados) }
        tvStudentRegistration.text = if (perfil.matricula.isNotBlank()) {
            getString(R.string.perfil_matricula_formato, perfil.matricula)
        } else {
            getString(R.string.perfil_traco)
        }
        tvStudentClass.text = perfil.curso.ifBlank { getString(R.string.perfil_traco) }
        if (perfil.email.isNotBlank()) {
            tvStudentNumber.text = perfil.email
            tvStudentNumber.visibility = View.VISIBLE
        } else {
            tvStudentNumber.visibility = View.GONE
        }
    }

    private fun exibirLoadingPerfil() {
        if (!isAdded) return
        profileProgress.visibility = View.VISIBLE
        btnReloadProfile.visibility = View.INVISIBLE
    }

    private fun esconderLoadingPerfil() {
        if (!isAdded) return
        profileProgress.visibility = View.GONE
        btnReloadProfile.visibility = View.VISIBLE
    }

    private fun exibirPerfilVazio() {
        updateProfileViews(Perfil("", "", "", ""))
    }

    private fun Perfil.temDados(): Boolean =
        nome.isNotBlank() || matricula.isNotBlank() || curso.isNotBlank() || email.isNotBlank()
}