package com.bigfish.dshpet;

import android.view.View;

import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewModelStoreOwner;
import androidx.lifecycle.ViewTreeLifecycleOwner;
import androidx.lifecycle.ViewTreeViewModelStoreOwner;
import androidx.savedstate.SavedStateRegistryOwner;
import androidx.savedstate.ViewTreeSavedStateRegistryOwner;

/**
 * 把 Compose 必需的三个 ViewTree owner 挂到一个 View 上。
 *
 * <p>**为什么这个小东西要用 Java 写**（2026-10-25，见 progress.md §18）：
 * `ViewTreeLifecycleOwner` / `ViewTreeSavedStateRegistryOwner` / `ViewTreeViewModelStoreOwner`
 * 三个类确实在编译 classpath 上（javap 可见 public static set(View, Owner)），但 Kotlin 侧
 * `import androidx.lifecycle.ViewTreeLifecycleOwner` 一律报 `Unresolved reference`，
 * 清增量缓存、改导入写法都无效。javac 不读 Kotlin metadata，能正常解析这三个符号，
 * 于是把它压成一个包内静态方法给 Kotlin 调用——类型安全、无反射、无运行期风险。
 *
 * <p>缺其中任何一个，Compose 会在 `AndroidComposeView.onAttachedToWindow` 抛
 * `IllegalStateException: Composed into the View which doesn't propagate ViewTreeLifecycleOwner!`，
 * 所以三个必须一起装。
 */
final class ComposeOwnerInstaller {

    private ComposeOwnerInstaller() {
    }

    static void install(
            View view,
            LifecycleOwner lifecycleOwner,
            SavedStateRegistryOwner savedStateRegistryOwner,
            ViewModelStoreOwner viewModelStoreOwner) {
        ViewTreeLifecycleOwner.set(view, lifecycleOwner);
        ViewTreeSavedStateRegistryOwner.set(view, savedStateRegistryOwner);
        ViewTreeViewModelStoreOwner.set(view, viewModelStoreOwner);
    }
}