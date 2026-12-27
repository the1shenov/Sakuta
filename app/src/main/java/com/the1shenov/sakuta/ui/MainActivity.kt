package com.the1shenov.sakuta.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.the1shenov.sakuta.R
import com.the1shenov.sakuta.SakutaApp
import com.the1shenov.sakuta.domain.AmountParseError
import com.the1shenov.sakuta.domain.MoneyParser

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val dao = (application as SakutaApp).database.probeEntryDao()
        setContent {
            SakutaTheme {
                val vm: ProbeViewModel = viewModel(factory = ProbeViewModel.factory(dao))
                val state by vm.uiState.collectAsStateWithLifecycle()
                ProbeScreen(
                    state = state,
                    onInputChange = vm::onInputChange,
                    onSaveClick = vm::onSaveClick,
                    onRetryReadClick = vm::onRetryReadClick,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProbeScreen(
    state: ProbeUiState,
    onInputChange: (String) -> Unit,
    onSaveClick: () -> Unit,
    onRetryReadClick: () -> Unit,
) {
    val errorText = when (val err = state.error) {
        null -> null
        ProbeInputError.SaveFailed -> stringResource(R.string.error_save)
        is ProbeInputError.Parse -> when (err.error) {
            AmountParseError.EMPTY -> stringResource(R.string.error_empty)
            AmountParseError.INVALID_FORMAT -> stringResource(R.string.error_format)
            AmountParseError.TOO_MANY_FRACTION_DIGITS -> stringResource(R.string.error_fraction)
            AmountParseError.ZERO_NOT_ALLOWED -> stringResource(R.string.error_zero)
            AmountParseError.OVERFLOW -> stringResource(R.string.error_overflow)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(text = stringResource(R.string.s0_title)) })
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "input_form") {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    OutlinedTextField(
                        value = state.input,
                        onValueChange = onInputChange,
                        enabled = !state.isSaving,
                        label = { Text(stringResource(R.string.amount_label)) },
                        placeholder = { Text("17,00") },
                        isError = errorText != null,
                        supportingText = errorText?.let { msg -> { Text(msg) } },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.headlineLarge,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Decimal,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { onSaveClick() }),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Button(
                        onClick = onSaveClick,
                        enabled = !state.isSaving,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.save),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }

                    Text(
                        text = stringResource(R.string.saved_from_db),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            when (val entriesState = state.entriesState) {
                EntriesLoadState.Loading -> {
                    item(key = "loading") {
                        Text(
                            text = stringResource(R.string.loading_db),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                EntriesLoadState.ReadError -> {
                    item(key = "read_error") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.error_read_db),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.error,
                            )
                            OutlinedButton(
                                onClick = onRetryReadClick,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.retry),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                            }
                        }
                    }
                }
                is EntriesLoadState.Loaded -> {
                    if (entriesState.entries.isEmpty()) {
                        item(key = "empty") {
                            Text(
                                text = stringResource(R.string.empty_list),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        items(entriesState.entries, key = { it.id }) { entry ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(
                                        text = MoneyParser.formatKgs(entry.amountMinor),
                                        style = MaterialTheme.typography.headlineLarge,
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "${entry.amountMinor} тыйынов · #${entry.id}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
