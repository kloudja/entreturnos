plugins { kotlin("jvm") }
kotlin { jvmToolchain(17) }
tasks.register<JavaExec>("parserTest") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("escala.ParserTestKt")
    workingDir(rootProject.projectDir)
}
tasks.check { dependsOn("parserTest") }
