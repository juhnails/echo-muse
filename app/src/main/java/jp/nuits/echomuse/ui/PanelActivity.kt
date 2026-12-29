package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import jp.nuits.echomuse.service.HomePanel

/**
 * Tela do painel da casa (rota echomuse://panel, acao panel.open).
 * Carrega a pagina do painel no endereco local ja configurado no aparelho
 * (preferencia home_panel; caminho em panel_path, padrao "/").
 * Navegacao restrita ao mesmo host local. Voltar = panel.close:
 * retorna para a tela inicial do avatar (MainActivity).
 */
class PanelActivity : Activity() {
    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = HomePanel.panelUrl(this)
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
                        // So o host local do painel; nada de sair para a internet.
                        return target.host != allowedHost
                    }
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
