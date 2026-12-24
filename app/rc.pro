# Maintain stable serialization names across sidecars, presets and report upgrades.
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,AnnotationDefault
-keep,allowoptimization @kotlinx.serialization.Serializable class studio.galaxy.model.** { *; }
-keep,allowoptimization class studio.galaxy.model.**$$serializer { *; }
-keep,allowoptimization class studio.galaxy.model.**$Companion { *; }
