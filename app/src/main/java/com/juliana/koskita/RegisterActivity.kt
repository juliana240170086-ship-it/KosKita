package com.juliana.koskita

import android.content.Intent
import android.os.Bundle
import android.util.Patterns
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.UserProfileChangeRequest
import com.google.firebase.firestore.FirebaseFirestore
import com.juliana.koskita.databinding.ActivityRegisterBinding

class RegisterActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRegisterBinding
    private lateinit var auth: FirebaseAuth
    private lateinit var db: FirebaseFirestore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRegisterBinding.inflate(layoutInflater)
        setContentView(binding.root)

        auth = FirebaseAuth.getInstance()
        db = FirebaseFirestore.getInstance()

        binding.btnRegister.setOnClickListener {
            validateAndRegister()
        }

        binding.tvGoToLogin.setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }
    }

    private fun validateAndRegister() {
        val name = binding.etNameReg.text.toString().trim()
        val email = binding.etEmailReg.text.toString().trim()
        val password = binding.etPasswordReg.text.toString().trim()

        binding.tilNameReg.error = null
        binding.tilEmailReg.error = null
        binding.tilPasswordReg.error = null

        if (name.isEmpty()) {
            binding.tilNameReg.error = getString(R.string.err_empty_name)
            binding.etNameReg.requestFocus()
            return
        }
        if (email.isEmpty()) {
            binding.tilEmailReg.error = getString(R.string.err_empty_email)
            binding.etEmailReg.requestFocus()
            return
        }
        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            binding.tilEmailReg.error = getString(R.string.err_invalid_email)
            binding.etEmailReg.requestFocus()
            return
        }
        if (password.isEmpty()) {
            binding.tilPasswordReg.error = getString(R.string.err_empty_password)
            binding.etPasswordReg.requestFocus()
            return
        }
        if (password.length < 6) {
            binding.tilPasswordReg.error = getString(R.string.err_short_password)
            binding.etPasswordReg.requestFocus()
            return
        }

        setLoading(true)
        auth.createUserWithEmailAndPassword(email, password)
            .addOnSuccessListener { result ->
                val user = result.user
                val profileUpdates = UserProfileChangeRequest.Builder()
                    .setDisplayName(name)
                    .build()

                val usersCol = getString(R.string.register_col_users)
                val uidField = getString(R.string.register_field_uid)
                val nameField = getString(R.string.register_field_name)
                val emailField = getString(R.string.register_field_email)
                val kosNameField = getString(R.string.register_field_kos_name)
                val roomNumberField = getString(R.string.register_field_room_number)
                val defaultKosName = getString(R.string.register_default_kos_name)
                val defaultRoomNumber = getString(R.string.register_default_room_number)

                user?.updateProfile(profileUpdates)?.addOnCompleteListener {
                    val userData = hashMapOf(
                        uidField to user.uid,
                        nameField to name,
                        emailField to email,
                        kosNameField to defaultKosName,
                        roomNumberField to defaultRoomNumber
                    )
                    db.collection(usersCol).document(user.uid).set(userData)
                        .addOnCompleteListener {
                            setLoading(false)
                            Toast.makeText(
                                this,
                                getString(R.string.msg_register_success),
                                Toast.LENGTH_SHORT
                            ).show()
                            val intent = Intent(this, MainActivity::class.java)
                            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                            startActivity(intent)
                            finish()
                        }
                }
            }
            .addOnFailureListener { e ->
                setLoading(false)
                val alreadyInUseToken = getString(R.string.register_err_token_already_in_use)
                val networkToken = getString(R.string.register_err_token_network)
                val errorMsg = when {
                    e.message?.contains(alreadyInUseToken, ignoreCase = true) == true ->
                        getString(R.string.err_email_already_in_use)
                    e.message?.contains(networkToken, ignoreCase = true) == true ->
                        getString(R.string.err_network_title)
                    else -> getString(R.string.err_register_failed, e.localizedMessage.orEmpty())
                }
                Toast.makeText(this, errorMsg, Toast.LENGTH_LONG).show()
            }
    }

    private fun setLoading(isLoading: Boolean) {
        binding.progressBarReg.visibility = if (isLoading) View.VISIBLE else View.GONE
        binding.btnRegister.isEnabled = !isLoading
    }
}