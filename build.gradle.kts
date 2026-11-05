plugins {
	id("java")
}

repositories {
	maven("https://maven.fabricmc.net/")
	mavenCentral()
}

dependencies {
	implementation("net.fabricmc:fabric-loader:0.15.11")
	implementation("net.fabricmc:sponge-mixin:0.13.3+mixin.0.8.5")
}

tasks.processResources {
	val version = version
	inputs.property("version", version)

	filesMatching("fabric.mod.json") {
		expand("version" to version)
	}
}

tasks.withType<JavaCompile>().configureEach {
	options.release = 21
}

tasks.jar {
	from("LICENSE") {
		rename { "LICENSE_quickdraw" }
	}
}
