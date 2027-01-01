// The blank line in goal.txt runs this hook without starting a nested Maven build.
def pom = new groovy.xml.XmlSlurper().parse(new File(context.projectDir, 'pom.xml'))
assert pom.groupId.text() == 'org.example'
assert pom.artifactId.text() == 'demo-server'
assert pom.version.text() == '1.0-SNAPSHOT'
assert pom.parent.version.text() ==~ /[0-9].*/
assert pom.properties.'java.version'.text().isInteger()
assert pom.dependencyManagement.dependencies.dependency.version.text() ==~ /[0-9].*/
assert pom.dependencies.dependency.artifactId*.text().contains('factcast-store')
assert !pom.dependencies.dependency.groupId*.text().contains('org.testcontainers')

def source = new File(context.projectDir, 'src/main/java/org/example/server/FactCastServerApplication.java')
assert source.text.contains('package org.example.server;')
def config = new File(context.projectDir, 'src/main/resources/application.properties')
assert config.text.contains('spring.application.name=demo-server')
assert config.text.contains('spring.datasource.url=jdbc:postgresql://')
assert config.text.contains('spring.grpc.server.address=127.0.0.1')
assert config.text.contains('spring.grpc.server.port=9090')
assert config.text.contains('factcast.security.enabled=false')
return true
