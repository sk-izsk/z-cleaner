# Shizuku starts this class by name in its own process.
-keep class com.zsk.zcleaner.access.ShellService { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod
# Kadb makes its key through Bouncy Castle, which finds these by name. The list is Tellyscope's (GPL-3.0).
-keep class org.bouncycastle.jcajce.provider.asymmetric.RSA$Mappings { <init>(); }
-keep class org.bouncycastle.jcajce.provider.asymmetric.X509$Mappings { <init>(); }
-keep class org.bouncycastle.jcajce.provider.asymmetric.rsa.DigestSignatureSpi$SHA256 { <init>(); }
-keep class org.bouncycastle.jcajce.provider.asymmetric.rsa.KeyFactorySpi { <init>(); }
-keep class org.bouncycastle.jcajce.provider.asymmetric.x509.CertificateFactory { <init>(); }
-dontwarn org.bouncycastle.**
# Pairing reaches Android's own TLS by name.
-keep class com.flyfishxu.kadb.** { *; }
