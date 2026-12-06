# 保留注解、内部类与泛型签名，供序列化、Room 与协程元数据在运行时读取
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod

# kotlinx.serialization 通过伴生对象与生成的 $$serializer 反射定位序列化器
-dontnote kotlinx.serialization.**
-keep @kotlinx.serialization.Serializable class ** { *; }
-keep,includedescriptorclasses class com.voca.speaker.**$$serializer { *; }
-keepclassmembers class com.voca.speaker.** {
    *** Companion;
}
-keepclasseswithmembers class com.voca.speaker.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room 通过反射实例化生成的数据库实现类并绑定表结构
-keep class com.voca.speaker.data.db.VocaDatabase { *; }
-keep class com.voca.speaker.data.db.VocaDatabase_Impl { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class ** { *; }
-keep @androidx.room.Dao class ** { *; }

# 保留数据层与领域层模型，避免供应商报文与本地持久化的反射/序列化成员被裁剪
-keep class com.voca.speaker.data.** { *; }
-keep class com.voca.speaker.domain.** { *; }

# ONNX Runtime（Silero VAD）JNI 原生回调依赖固定类与方法签名
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# OkHttp / Okio 引用了非 Android 运行时的可选 TLS 与注解类，抑制 R8 缺失类报错
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Tink 引用了仅编译期使用的 ErrorProne 注解，运行时不存在这些类
-dontwarn com.google.errorprone.annotations.**

# release 包剥离冗余调试日志，保留 w/e 等故障诊断输出
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}
