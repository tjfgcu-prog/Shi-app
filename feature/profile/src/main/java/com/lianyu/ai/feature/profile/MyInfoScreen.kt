package com.lianyu.ai.feature.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.lianyu.ai.common.UserSelfProfile
import com.lianyu.ai.uicommon.component.SettingsTopBar

private val Accent = Color(0xFF07C160)
private val GENDER_OPTIONS = listOf("男", "女", "其他")

/**
 * 我的信息：角色眼中的你。
 * 只有性别、年龄、体型、补充说明；姓名在「我」页点名字修改（这个名字就是角色看到的姓名）。
 * 这些信息提供给所有角色，包括群聊。
 */
@Composable
fun MyInfoScreen(
    onNavigateBack: () -> Unit,
    viewModel: MyInfoViewModel = viewModel()
) {
    val colorScheme = MaterialTheme.colorScheme
    val userName by viewModel.userName.collectAsState()
    val userAvatar by viewModel.userAvatar.collectAsState()
    val initial = remember { viewModel.getSelf() }
    var gender by remember { mutableStateOf(initial.gender) }
    var age by remember { mutableStateOf(initial.age) }
    var body by remember { mutableStateOf(initial.body) }
    var note by remember { mutableStateOf(initial.note) }

    Scaffold(
        modifier = Modifier.fillMaxSize().background(colorScheme.background),
        containerColor = colorScheme.background,
        topBar = {
            SettingsTopBar(
                title = "我的信息",
                onNavigateBack = onNavigateBack,
                actions = {
                    TextButton(onClick = {
                        viewModel.save(gender.trim(), age.trim(), body.trim(), note.trim())
                        onNavigateBack()
                    }) { Text("保存", color = Accent, fontWeight = FontWeight.SemiBold) }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            // 顶部：头像 + 角色看到的姓名
            InfoCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(56.dp).clip(CircleShape).background(Color(0xFFE5E5E5)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (userAvatar != null) {
                            AsyncImage(
                                model = userAvatar,
                                contentDescription = userName,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Icon(Icons.Filled.Person, userName, tint = Color(0xFFAAAAAA), modifier = Modifier.size(28.dp))
                        }
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Column {
                        Text(
                            userName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            "这是角色看到的你的姓名。想改名，回「我」页点名字。",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 性别 + 年龄
            InfoCard {
                SectionLabel("性别")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GENDER_OPTIONS.forEach { option ->
                        GenderChip(
                            text = option,
                            selected = gender == option,
                            // 再点一次已选中的，取消选择（回到未填）
                            onClick = { gender = if (gender == option) "" else option }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                SectionLabel("年龄")
                InfoField(
                    value = age,
                    onValueChange = { age = it.filter(Char::isDigit).take(3) },
                    placeholder = "如：22",
                    keyboardType = KeyboardType.Number
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 体型
            InfoCard {
                SectionLabel("体型")
                InfoField(
                    value = body,
                    onValueChange = { body = it.take(UserSelfProfile.BODY_MAX) },
                    placeholder = "如：身高175cm，偏瘦，短发",
                    minLines = 2,
                    counter = "${body.length}/${UserSelfProfile.BODY_MAX}"
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 补充说明
            InfoCard {
                SectionLabel("补充说明")
                Text(
                    "写下角色看到的、了解的你：职业、希望被怎么称呼、境界、喜好、习惯……想让角色记住的都可以写在这里。",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                InfoField(
                    value = note,
                    onValueChange = { note = it.take(UserSelfProfile.NOTE_MAX) },
                    placeholder = "如：在读研究生，喜欢猫和爵士乐，希望你叫我小鱼",
                    minLines = 6,
                    counter = "${note.length}/${UserSelfProfile.NOTE_MAX}"
                )
            }

            Spacer(modifier = Modifier.height(48.dp))
        }
    }
}

@Composable
private fun InfoCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 18.dp, vertical = 16.dp)
    ) {
        content()
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

@Composable
private fun GenderChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) Accent.copy(alpha = 0.12f) else colorScheme.surface)
            .border(1.dp, if (selected) Accent else colorScheme.outline, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Accent else colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun InfoField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    minLines: Int = 1,
    counter: String? = null
) {
    val colorScheme = MaterialTheme.colorScheme
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text(placeholder, fontSize = 14.sp) },
        singleLine = minLines == 1,
        minLines = minLines,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        supportingText = counter?.let { { Text(it) } },
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Accent,
            unfocusedBorderColor = colorScheme.outline,
            focusedContainerColor = colorScheme.surface,
            unfocusedContainerColor = colorScheme.surface
        )
    )
}
