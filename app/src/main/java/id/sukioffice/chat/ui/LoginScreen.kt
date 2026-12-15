package id.sukioffice.chat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import id.sukioffice.chat.AppContainer
import id.sukioffice.chat.data.PinHasher

/**
 * Gerbang login Owner. Ini kunci PIN lokal perangkat (hash tersimpan
 * terenkripsi), bukan akun server: relay belum memverifikasi identitas
 * Owner, jadi labelnya jujur di layar. Sesi bertahan sampai logout.
 */
@Composable
fun LoginScreen(container: AppContainer, onLoggedIn: () -> Unit) {
    val registered = container.ownerStore.isRegistered
    var name by remember { mutableStateOf(container.ownerStore.ownerName) }
    var pin by remember { mutableStateOf("") }
    var pinConfirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("Suki Chat", style = MaterialTheme.typography.headlineMedium)
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            if (registered) "Masuk sebagai Owner pengendali agen"
            else "Buat akun Owner pengendali agen",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            "Login ini kunci PIN lokal di perangkat ini (tersimpan terenkripsi), " +
                "bukan akun server. Setelah masuk, kamu bisa memilih agen mana pun " +
                "(Muse, Manus, atau penyedia lain) untuk chat satu-satu dan Ujian Agen.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(16.dp))
        if (!registered) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Nama Owner") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
        OutlinedTextField(
            value = pin,
            onValueChange = { pin = it.filter { c -> c.isDigit() }.take(12) },
            label = { Text("PIN (4-12 angka)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth()
        )
        if (!registered) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = pinConfirm,
                onValueChange = { pinConfirm = it.filter { c -> c.isDigit() }.take(12) },
                label = { Text("Ulangi PIN") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (error.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = {
                error = when {
                    !PinHasher.isValidPin(pin) -> "PIN harus 4-12 angka."
                    !registered && pin != pinConfirm -> "PIN ulangan tidak sama."
                    !registered && !container.ownerStore.register(name, pin) -> "Gagal membuat akun Owner."
                    registered && !container.ownerStore.login(pin) -> "PIN salah."
                    else -> {
                        onLoggedIn()
                        ""
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (registered) "Masuk" else "Buat akun & masuk")
        }
    }
}
