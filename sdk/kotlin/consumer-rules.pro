# The SDK finds backends by class name (DEFAULT_BACKENDS) and creates them by reflection, in the app and in the
# engine process: an object's INSTANCE, a constructor taking a Context, or one without arguments.
-keep class * implements ai.fanak.den.core.backend.DenBackend {
    public <init>();
    public <init>(android.content.Context);
    public static ** INSTANCE;
}
