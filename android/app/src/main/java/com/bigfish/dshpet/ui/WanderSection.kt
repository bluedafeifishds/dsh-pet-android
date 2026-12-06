package com.bigfish.dshpet.ui

import androidx.compose.runtime.Composable
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.R

/** The wander module's one switch; switching it off parks every pet in its idle loop. */
@Composable
fun WanderSection(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    SettingSwitch(R.string.wander, options.wander) { onChanged(options.copy(wander = it)) }
}
