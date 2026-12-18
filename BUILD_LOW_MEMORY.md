# Building this app on a small machine (2 GB RAM)

The default Gradle memory settings do not fit a 2 GB box with 2 cores. The build gets through kapt
and then dies silently inside `:app:compileDebugKotlin` - no error, no BUILD FAILED, just a stopped
log and a dead daemon. That is an OOM kill, not a code problem.

What works, measured on a 2 GB / 2 core machine (JDK 17, Gradle 8.13, AGP 8.13.2):

```
# gradle.properties - use these ONLY as a local override, do not commit them as the project default
org.gradle.jvmargs=-Xmx640m -XX:MaxMetaspaceSize=256m -Dfile.encoding=UTF-8
kotlin.daemon.jvmargs=-Xmx256m
kotlin.daemon.jvm.options=-Xmx256m
kotlin.compiler.execution.strategy=in-process
org.gradle.parallel=false
org.gradle.workers.max=1
org.gradle.caching=true
android.useAndroidX=true
```

Run with `--no-daemon`. Also set `sdk.dir` in `local.properties` (point it at your SDK; it is not
committed). SDK packages needed: `platform-tools`, `platforms;android-36`, `build-tools;36.0.0`,
plus accepted licences.

With those settings:

- `./gradlew :app:compileDebugKotlin --no-daemon` completes in a few minutes.
- `./gradlew :app:testDebugUnitTest --tests com.orion.templete.ColdStartRetryHostTest --no-daemon`
  is BUILD SUCCESSFUL, 4 tests, 0 failures.

Notes:
- Expect "The Daemon will expire after the build after running out of JVM Metaspace". Harmless at
  these sizes; the next build starts a fresh daemon.
- If a build is killed mid-flight the box can stay saturated and even `pgrep` stops returning.
  `pkill -9 -f GradleDaemon; pkill -9 -f KotlinCompileDaemon; pkill -9 -f gradlew` clears it.
- Never commit the starved settings as the project default: they are a workaround for the machine,
  not a better build configuration.
