package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import jp.nuits.echomuse.service.HomePanel

/**
 * Tela do painel da casa (rota echomuse://panel, acao panel.open).
 * panel_path "/echo-panel" = painel novo embutido (assets/panel.html,
 * liquid glass + ceu vivo) com dados reais via ponte nativa HomePanel;
 * qualquer outro caminho carrega a pagina no endereco local configurado
 * (painel original). Voltar = panel.close: tela inicial do avatar.
 */
class PanelActivity : Activity() {
    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val embedded = HomePanel.panelPath(this) == "/echo-panel"
        val url = if (embedded) "file:///android_asset/panel.html" else HomePanel.panelUrl(this)
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0B1639.toInt()) }
        if (url == null) {
            root.addView(TextView(this).apply {
                text = "Painel ainda não configurado nesta Echo."
                setTextColor(Color.WHITE)
                textSize = 24f
                gravity = Gravity.CENTER
            }, MATCH_PARENT, MATCH_PARENT)
        } else {
            val allowedHost = Uri.parse(url).host
            val view = WebView(this).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?, request: WebResourceRequest?,
                    ): Boolean {
                        val target = request?.url ?: return true
                        // Painel embutido: so a propria pagina local.
                        if (embedded) return target.scheme != "file"
                        // So o host local do painel; nada de sair para a internet.
                        return target.host != allowedHost
                    }
                }
                if (embedded) {
                    // Ponte nativa: status/comando reais do painel local,
                    // validacao de catalogo igual ao controle por voz.
                    addJavascriptInterface(object {
                        @JavascriptInterface
                        fun status(): String = HomePanel.status(this@PanelActivity).toString()

                        @JavascriptInterface
                        fun command(action: String): String =
                            HomePanel.command(this@PanelActivity, action).toString()
                    }, "EchoPanel")
                }
                loadUrl(url)
            }
            web = view
            root.addView(view, MATCH_PARENT, MATCH_PARENT)
        }
        // Botao voltar discreto no canto, mesma rota do panel.close.
        root.addView(TextView(this).apply {
            text = "‹ Voltar"
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            setBackgroundColor(0x66000000)
            setPadding(28, 14, 28, 14)
            contentDescription = "Voltar"
            setOnClickListener { closePanel() }
        }, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; leftMargin = 16; topMargin = 16 })
        setContentView(root)
    }

    private fun closePanel() {
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // panel.close: volta para a tela inicial do avatar.
        closePanel()
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }
}
