package com.stokeenvios.injectids

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.util.concurrent.Executors

class LoginActivity : ComponentActivity() {

    private lateinit var store: LoopStateStore
    private val executor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = LoopStateStore(this)

        if (store.loggedInUserId.isNotBlank()) {
            openMain()
            return
        }

        setContentView(R.layout.activity_login)

        val etTelefone = findViewById<EditText>(R.id.etTelefone)
        val etSenha = findViewById<EditText>(R.id.etSenha)
        val btnLogin = findViewById<Button>(R.id.btnLogin)
        val tvStatus = findViewById<TextView>(R.id.tvLoginStatus)

        etTelefone.setText(store.userPhone)

        btnLogin.setOnClickListener {
            val loginUrl = store.loginUrl
            val telefone = etTelefone.text.toString().trim()
            val senha = etSenha.text.toString()

            if (telefone.isEmpty() || senha.isEmpty()) {
                tvStatus.text = "Preencha telefone e senha."
                return@setOnClickListener
            }

            btnLogin.isEnabled = false
            tvStatus.text = "Autenticando..."

            executor.execute {
                try {
                    val result = AuthApiClient.login(loginUrl, telefone, senha)
                    runOnUiThread {
                        btnLogin.isEnabled = true
                        if (result.success) {
                            store.userPhone = telefone.replace(Regex("\\D"), "")
                            store.loggedInUserId = result.userId
                            store.appendLog("Login OK (driverId=${result.userId}).")
                            Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                            openMain()
                        } else {
                            tvStatus.text = result.message
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        btnLogin.isEnabled = true
                        tvStatus.text = "Erro de conexão: ${e.message}"
                    }
                }
            }
        }
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }
}
