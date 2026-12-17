# 第三方组件与许可说明

本安装包包含以下第三方组件。各组件的完整许可文本随其发行物提供，或在下列项目主页可查。

| 组件 | 版本 | 许可 | 项目主页 |
| --- | --- | --- | --- |
| Microsoft Build of OpenJDK（jlink 精简运行时） | 21.0.12.1 | GPLv2 with Classpath Exception；许可文本见 `runtime/jre/legal/` | https://learn.microsoft.com/java/openjdk/ |
| Node.js（仅 `node.exe`） | 24.14.0 | MIT；见 `node-LICENSE.txt` | https://nodejs.org/ |
| React / ReactDOM（编译进前端静态资源） | 19.x | MIT；见 `react-LICENSE.txt` | https://react.dev/ |
| Spring Boot / Spring Framework | 3.5.x / 6.2.x | Apache License 2.0 | https://spring.io/ |
| Apache Tomcat（嵌入式） | 10.1.x | Apache License 2.0 | https://tomcat.apache.org/ |
| Jackson | 2.21.x | Apache License 2.0 | https://github.com/FasterXML/jackson |
| Logback | 1.5.x | EPL 1.0 / LGPL 2.1 | https://logback.qos.ch/ |
| SLF4J | 2.0.x | MIT | https://www.slf4j.org/ |
| HikariCP | 6.3.x | Apache License 2.0 | https://github.com/brettwooldridge/HikariCP |
| Hibernate Validator / Jakarta Validation API | 8.0.x / 3.0.x | Apache License 2.0 | https://hibernate.org/validator/ |
| SQLite JDBC（Xerial） | 3.50.x | Apache License 2.0 | https://github.com/xerial/sqlite-jdbc |
| SQLite（内嵌数据库引擎） | 3.50.x | Public Domain（SQLite 许可） | https://sqlite.org/ |
| ICU4J | 79.1 | Unicode License V3 | https://github.com/unicode-org/icu |
| SnakeYAML | 2.4 | Apache License 2.0 | https://bitbucket.org/snakeyaml/snakeyaml |
| Log4j API（SLF4J 桥接） | 2.24.x | Apache License 2.0 | https://logging.apache.org/log4j/ |
| Micrometer | 1.15.x | Apache License 2.0 | https://micrometer.io/ |
| JBoss Logging | 3.6.x | Apache License 2.0 | https://github.com/jboss-logging/jboss-logging |
| ClassMate | 1.7.x | Apache License 2.0 | https://github.com/cowtowncoder/java-classmate |
| Jakarta Annotation API | 2.1.1 | EPL 2.0 | https://github.com/eclipse-ee4j/common-annotations-api |
| Spring JCL（commons-logging 桥接） | 6.2.x | Apache License 2.0 | https://spring.io/ |

说明：

- 本程序内嵌 SQLite（通过 Xerial SQLite JDBC 驱动）保存数据，数据文件位于用户数据目录的 `data/worklog.db`，无需用户安装任何数据库服务。
- 安装包只包含程序运行所需的编译产物（jar、前端静态资源、精简 JRE、Node 运行时）与 Claude Code skill 文本，不包含开发源码仓库、测试数据或 token。
