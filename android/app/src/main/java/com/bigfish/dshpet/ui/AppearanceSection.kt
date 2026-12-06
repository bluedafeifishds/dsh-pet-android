package com.bigfish.dshpet.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.R

/**
 * 桌宠大小。
 *
 * dsh250：拖动中**实时预览**（`rememberLivePreview`，只动内存 + 33ms 节流），
 * 松手才落盘（`onFinished`）。以前的 `changed = { draft = it }` 只改百分比数字，
 * 宠物本体不动 —— 用户"调的时候看不见宠物变"就是这么来的。
 *
 * 预览值没提交就离开页面时，由 [SliderCommitOnDispose] 提交（选"提交"而不是"回滚"：
 * 用户已经看到宠物变了，回滚会让它跳回去）。
 */
@Composable
fun AppearanceSection(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    var draft by remember(options.size) { mutableStateOf(options.size) }
    val preview = rememberLivePreview()
    var previewed by remember { mutableStateOf(false) }
    SliderCommitOnDispose(
        previewed = { previewed },
        commit = { onChanged(options.copy(size = draft)) },
    )
    SettingSlider(label = R.string.pet_size,
        valueText = "${(draft * 100).toInt()}%",
        value = draft,
        range = .6f..1.6f,
        changed = { v ->
            draft = v
            previewed = true
            preview(options.copy(size = v))
        },
        onFinished = {
            previewed = false
            onChanged(options.copy(size = draft))
        })
}
