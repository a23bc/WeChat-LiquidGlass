# LSPosed instantiates the module entry reflectively, by the class name
# listed in META-INF/xposed/java_init.list.
-keep class io.github.liuran001.mmliquidglass.LiquidGlassModule { *; }

# GlasmioOverlay reaches ViewTreeLifecycleOwner reflectively when the host
# app's view tree carries no lifecycle owner of its own.
-keep class androidx.lifecycle.ViewTreeLifecycleOwner { *; }

# The saved-state owner tag compose 1.12 also requires on the ComposeView;
# reached the same reflective way for the same classpath quirk.
-keep class androidx.savedstate.ViewTreeSavedStateRegistryOwner { *; }
