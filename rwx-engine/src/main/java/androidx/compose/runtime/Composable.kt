// Host boundary stub: Compose runtime @Composable annotation. The headless
// engine does not run Compose UI; the annotation only keeps mod-api UI adapters
// source-compilable.
package androidx.compose.runtime

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE, AnnotationTarget.PROPERTY_GETTER)
annotation class Composable
