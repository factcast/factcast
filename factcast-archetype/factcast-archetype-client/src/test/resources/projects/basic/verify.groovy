// The blank line in goal.txt runs this hook without starting a nested Maven build.
def pom = new groovy.xml.XmlSlurper().parse(new File(context.projectDir, 'pom.xml'))
assert pom.groupId.text() == 'org.example'
assert pom.artifactId.text() == 'demo-client'
assert pom.version.text() == '1.0-SNAPSHOT'
assert pom.parent.version.text() ==~ /[0-9].*/
assert pom.properties.'java.version'.text().isInteger()
assert pom.dependencyManagement.dependencies.dependency.version.text() ==~ /[0-9].*/
assert pom.dependencies.dependency.artifactId*.text().contains('factcast-factus')

def source = new File(context.projectDir, 'src/main/java/org/example/client/FactusClientApplication.java')
assert source.text.contains('package org.example.client;')
def config = new File(context.projectDir, 'src/main/resources/application.properties')
assert config.text.contains('spring.application.name=demo-client')
assert config.text.contains('spring.grpc.client.channel.factstore.target=static://127.0.0.1:9090')
return true
