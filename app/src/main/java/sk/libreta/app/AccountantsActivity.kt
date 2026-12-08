package sk.libreta.app

import android.content.DialogInterface
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton

/**
 * The owner hands out office logins: the accountant (read-only – sees all drivers, shifts and exports) or, with
 * [EXTRA_ROLE] = [Session.MANAGER], the warehouse manager (the same, plus adding drivers and setting their rates).
 */
class AccountantsActivity : AppCompatActivity() {

    private val listeners = Listeners()
    private lateinit var empty: TextView
    private val role by lazy { intent.getStringExtra(EXTRA_ROLE) ?: Session.ACCOUNTANT }
    private val manager get() = role == Session.MANAGER

    private val adapter = RowAdapter<Pair<String, String>> { row, (uid, email) ->
        row.title.text = email
        row.subtitle.text = if (manager) "pridáva vodičov a nastavuje sadzby · prehľady" else "len na čítanie · prehľady a export"
        row.value.text = ""
        row.itemView.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setMessage("Odobrať prístup účtu $email?")
                .setPositiveButton("Odobrať") { _, _ -> Repo.removeOfficeAccount(role, uid) }
                .setNegativeButton("Zrušiť", null)
                .show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        setupScreen(padBottom = true)
        title = if (manager) "Manažér skladu" else "Účtovníčka"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        findViewById<RecyclerView>(R.id.list).setup(adapter)
        empty = findViewById(R.id.empty)
        empty.text = if (manager) "Pridajte manažérovi skladu prístup tlačidlom +.\nPridáva vodičov, nastavuje im sadzby a vidí zárobky."
        else "Pridajte účtovníčke prístup tlačidlom +.\nUvidí všetko, ale nič nezmení."
        findViewById<FloatingActionButton>(R.id.fab).setOnClickListener { showAddDialog() }
    }

    override fun onStart() {
        super.onStart()
        Session.showErrors(this)
        listeners += Repo.listenOfficeAccounts(role) { accountants ->
            adapter.items = accountants
            empty.visibility = if (accountants.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    override fun onStop() {
        super.onStop()
        listeners.clear()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun showAddDialog() {
        val email = textField(
            this, if (manager) "E-mail manažéra" else "E-mail účtovníčky",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        )
        val password = textField(this, "Heslo", InputType.TYPE_CLASS_TEXT).apply { helperText = "Aspoň 6 znakov" }
        val signIn = "Android: v Librete podrží logo a prihlási sa. iPhone: otvorí libreta-sklad.web.app a zvolí prihlásenie e-mailom."
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (manager) "Prístup pre manažéra skladu" else "Prístup pre účtovníčku")
            .setIcon(R.drawable.ic_key)
            .setMessage(
                (if (manager) "Vytvorí sa mu prihlasovací účet. Bude pridávať vodičov, nastavovať im sadzby a uvidí, kto koľko zarobil. "
                else "Vytvorí sa jej prihlasovací účet. ") + "E-mail a heslo odovzdajte.\n$signIn"
            )
            .setView(dialogForm(this, email, password))
            .setPositiveButton("Vytvoriť", null)
            .setNegativeButton("Zrušiť", null)
            .show()
        val create = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        create.setOnClickListener {
            val mail = email.value.trim()
            val pass = password.value
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(mail).matches()) return@setOnClickListener run { email.error = "Neplatný e-mail" }
            if (pass.length < 6) return@setOnClickListener run { password.error = "Aspoň 6 znakov" }
            create.isEnabled = false
            Repo.addOfficeAccount(this, role, mail, pass) { error ->
                if (error == null) {
                    dialog.dismiss()
                    Toast.makeText(this, "Prístup vytvorený pre $mail", Toast.LENGTH_LONG).show()
                } else {
                    create.isEnabled = true
                    Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    companion object {
        const val EXTRA_ROLE = "role"
    }
}
