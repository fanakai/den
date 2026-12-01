# The engine calls these from C++ by name.
-keepclasseswithmembernames,includedescriptorclasses class ai.fanak.den.backend.llamacpp.** { native <methods>; }
-keep class ai.fanak.den.backend.llamacpp.EngineException { <init>(java.lang.String); }
-keep interface ai.fanak.den.backend.llamacpp.TextCallback { *; }
-keepclassmembers class * implements ai.fanak.den.backend.llamacpp.TextCallback { boolean onText(byte[]); }
