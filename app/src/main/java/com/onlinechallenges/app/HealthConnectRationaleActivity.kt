package com.onlinechallenges.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.onlinechallenges.app.ui.theme.OnlineChallengesTheme

/**
 * Экран-обоснование доступа к Health Connect: его открывает системный
 * PermissionController по action androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE.
 */
class HealthConnectRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            OnlineChallengesTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text("Доступ к Google Health Connect", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "«Онлайн челленджи» запрашивает только чтение количества шагов и сессий сна из " +
                                "Google Health Connect («Здоровье и спорт»). Эти данные используются, чтобы " +
                                "автоматически заполнять отметки по активностям «Шаги» и «Сон» и сразу " +
                                "начислять баллы в ваших челленджах. Данные не передаются третьим лицам; " +
                                "в публичный рейтинг попадают только итоговые баллы и отметки, как и раньше.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(Modifier.height(20.dp))
                        Button(onClick = { finish() }) { Text("Понятно") }
                    }
                }
            }
        }
    }
}
