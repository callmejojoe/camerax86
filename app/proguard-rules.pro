# Nothing in the app is looked up by name, so R8 can shorten and remove whatever it wants.
# The logs show crashes with their line numbers. The mapping is in build/outputs/mapping/release.
-keepattributes SourceFile,LineNumberTable
