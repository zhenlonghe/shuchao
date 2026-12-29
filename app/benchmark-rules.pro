# benchmark 构建专用：不混淆、不优化，采到的 profile 才是源码里的类名和方法签名。
# 只关混淆不够：R8 优化会把参数类型收窄（Composer → ComposerImpl）、合并类，采到的签名 release 打包时对不上，会被静默丢掉
-dontobfuscate
-dontoptimize
