# 保留崩溃堆栈行号，方便排查线上问题
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod
-renamesourcefileattribute SourceFile

# ONNX Runtime Java <-> libonnxruntime4j_jni.so 通过 JNI 反射查找类与方法，必须完整保留
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# 拾卷数据模型与可选私有源包入口保持稳定名称，防止反射加载失效
-keepclassmembers class com.storm.shijuan.data.** { *; }
-keep class com.storm.shijuan.privatepack.PrivateSourcePackImpl { *; }

# commons-compress 仅实际用到 tar/bz2，屏蔽未引入的可选解压器（xz/zstd/brotli）告警
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**

# OkHttp / Okio 可选 TLS 提供方忽略缺失警告
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
