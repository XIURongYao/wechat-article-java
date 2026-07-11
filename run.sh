#!/bin/bash
# 便捷编译运行脚本（无需配置MAVEN_HOME，自动用系统Maven+JDK8）
# 用法: ./run.sh [compile|run|package]

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
export JAVA_HOME='C:/java/jdk/jdk8'
export PATH="/c/java/jdk/jdk8/bin:$PATH"

MVN="java -classpath D:/work/maven/apache-maven-3.9.16/boot/plexus-classworlds-2.11.0.jar -Dclassworlds.conf=D:/work/maven/apache-maven-3.9.16/bin/m2.conf -Dmaven.home=D:/work/maven/apache-maven-3.9.16 -Dmaven.multiModuleProjectDirectory=$PROJECT_DIR org.codehaus.plexus.classworlds.launcher.Launcher"

ACTION=${1:-run}

case "$ACTION" in
  compile)
    $MVN clean compile -f "$PROJECT_DIR/pom.xml"
    ;;
  package)
    $MVN clean package -DskipTests -f "$PROJECT_DIR/pom.xml"
    echo "打包完成: $PROJECT_DIR/target/wechat-article-tool-1.0.0.jar"
    echo "运行: java -jar $PROJECT_DIR/target/wechat-article-tool-1.0.0.jar"
    ;;
  run|*)
    $MVN spring-boot:run -f "$PROJECT_DIR/pom.xml"
    ;;
esac
