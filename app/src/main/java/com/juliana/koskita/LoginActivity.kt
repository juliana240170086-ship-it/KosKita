package com.juliana.koskita

import android.content.Intent
import android.os.Bundle
import android.util.Patterns
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.juliana.koskita.databinding.ActivityLoginBinding

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var auth: FirebaseAuth

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        auth = FirebaseAuth.getInstance()

        binding.etEmail.doAfterTextChanged {
            binding.tilEmail.error = null
        }

        binding.etPassword.doAfterTextChanged {
            binding.tilPassword.error = null
        }

        binding.btnLogin.setOnClickListener {
            validateAndLogin()
        }

        binding.tvGoToRegister.setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
            finish()
        }

        binding.tvForgotPassword.setOnClickListener {
            val email = binding.etEmail.text.toString().trim()
            if (email.isEmpty() || !Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                binding.tilEmail.error = getString(R.string.err_invalid_email)
                binding.etEmail.requestFocus()
                return@setOnClickListener
            }
            binding.tilEmail.error = null
            auth.sendPasswordResetEmail(email)
                .addOnSuccessListener {
                    Toast.makeText(
                        this,
                        getString(R.string.msg_reset_password_sent, email),
                        Toast.LENGTH_LONG
                    ).show()
                }
                .addOnFailureListener { e ->
                    binding.tilEmail.error = getString(
                        R.string.err_reset_password_failed,
                        e.localizedMessage.orEmpty()
                    )
                }
        }
    }

    private fun validateAndLogin() {
        val email = binding.etEmail.text.toString().trim()
        val password = binding.etPassword.text.toString().trim()

        binding.tilEmail.error = null
        binding.tilPassword.error = null

        if (email.isEmpty()) {
            binding.tilEmail.error = getString(R.string.err_empty_email)
            binding.etEmail.requestFocus()
            return
        }
        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            binding.tilEmail.error = getString(R.string.err_invalid_email)
            binding.etEmail.requestFocus()
            return
        }
        if (password.isEmpty()) {
            binding.tilPassword.error = getString(R.string.err_empty_password)
            binding.etPassword.requestFocus()
            return
        }

        setLoading(true)
        auth.signInWithEmailAndPassword(email, password)
            .addOnSuccessListener {
                setLoading(false)
                Toast.makeText(this, getString(R.string.msg_login_success), Toast.LENGTH_SHORT).show()
                val intent = Intent(this, MainActivity::class.java)
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                startActivity(intent)
                finish()
            }
            .addOnFailureListener { e ->
                setLoading(false)
                when {
                    e is FirebaseAuthInvalidUserException ||
                            e.message?.contains("no user record", ignoreCase = true) == true ||
                            e.message?.contains("user not found", ignoreCase = true) == true -> {
                        binding.tilEmail.error = getString(R.string.err_user_not_found)
                        binding.etEmail.requestFocus()
                    }
                    e is FirebaseAuthInvalidCredentialsException &&
                            e.errorCode == "ERROR_INVALID_EMAIL" -> {
                        binding.tilEmail.error = getString(R.string.err_invalid_email)
                        binding.etEmail.requestFocus()
                    }
                    e is FirebaseAuthInvalidCredentialsException ||
                            e.message?.contains("password", ignoreCase = true) == true ||
                            e.message?.contains("credential", ignoreCase = true) == true -> {
                        binding.tilPassword.error = getString(R.string.err_wrong_password)
                        binding.etPassword.requestFocus()
                    }
                    e.message?.contains("network", ignoreCase = true) == true -> {
                        binding.tilPassword.error = getString(R.string.err_network_title)
                    }
                    else -> {
                        binding.tilPassword.error = getString(
                            R.string.err_login_failed,
                            e.localizedMessage.orEmpty()
                        )
                    }
                }
            }
    }

    private fun setLoading(isLoading: Boolean) {
        binding.progressBarLogin.visibility = if (isLoading) View.VISIBLE else View.GONE
        binding.btnLogin.isEnabled = !isLoading
    }
}