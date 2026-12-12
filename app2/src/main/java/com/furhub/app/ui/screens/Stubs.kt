// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.furhub.app.ui.theme.Fur

@Composable
internal fun PlaceholderScreen(title: String) {
    Box(Modifier.fillMaxSize().background(Fur.bg), contentAlignment = Alignment.Center) {
        Text(title, color = Fur.text)
    }
}
