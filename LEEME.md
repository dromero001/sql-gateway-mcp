# SQL Gateway MCP

Un servidor [MCP](https://modelcontextprotocol.io) que deja a un asistente de IA **explorar y consultar bases de
datos SQL con un único juego de herramientas**, con una seguridad que no depende de que el modelo se porte bien: solo
lectura impuesta en capas, resultados acotados, credenciales que el modelo nunca ve, columnas sensibles enmascaradas y
un registro de auditoría de cada llamada.

Kotlin sobre la JVM, con JDBC debajo: PostgreSQL, MySQL, MariaDB, SQL Server, SQLite y H2 vienen incluidos y se
prueban contra motores reales en la CI; cualquier otra base de datos con driver JDBC funciona dejando su JAR en
`drivers/`.

*Documentación completa en inglés: [README.md](README.md).*

## Qué lo distingue

- **La solo lectura se impone, no se pide.** Cada sentencia se analiza y clasifica, se ejecuta en una transacción de
  solo lectura que siempre se deshace, y al arrancar el servidor comprueba si la propia cuenta de la base de datos
  puede escribir.
- **Todos los límites están en el servidor**: tiempo máximo, filas, tamaño de celda y de respuesta. Un resultado
  recortado lo dice, y por qué límite.
- **Secretos por referencia**: la configuración guarda `env:CLAVE_VENTAS`, nunca la contraseña; las herramientas
  reciben el *nombre* de una conexión, nunca una URL ni un usuario.
- **Enmascarado** de columnas sensibles (IBAN, email, DNI…) por configuración.
- **Registro de auditoría** en JSON Lines: quién preguntó qué, cuándo y cuántas filas volvieron, nunca los datos.
- **Probado a conciencia**: más de 500 sentencias, la mayoría hostiles, contra el clasificador, una misma batería de contrato contra seis
  motores, y una prueba de defensa que manda escrituras saltándose el clasificador y comprueba que nada cambia.

## El modelo de amenazas, con honestidad

1. **Capa 1, el clasificador** (JSqlParser): una sola sentencia y solo consultas; nada de CTE que modifiquen datos,
   `SELECT … INTO`, bloqueos, secuencias, funciones de la lista negra del motor ni comentarios condicionales de MySQL.
   El SQL que no se entiende se rechaza; dos construcciones válidas que JSqlParser 5.4 no entiende (`GLOB` de SQLite y
   un nombre `sample`) se reescriben solo para el clasificador, con el propio léxico del parser, y se juzgan como
   cualquier otra sentencia (ADR 2). Antes que el parser, un lector propio corta el texto con las reglas de cada motor
   y rechaza lo que admita dos lecturas, para que nadie esconda una escritura en una cadena o un comentario.
2. **Capa 2, la transacción de solo lectura** del motor, y un rollback tras cada llamada.
3. **Capa 3, una cuenta de base de datos de solo lectura.**

> **Las capas 1 y 2 son defensa en profundidad. La garantía es la capa 3: dale al servidor una cuenta que no pueda
> escribir.** Ningún analizador sabe lo que hace cada función, y SQL Server, por ejemplo, no tiene transacción de
> solo lectura. `list_connections` y `--check-config` avisan cuando la cuenta puede escribir.

El enmascarado reduce la exposición accidental de datos personales, pero es por naturaleza un mejor esfuerzo: la
protección real de una columna es una vista o un permiso de columna. `hash` y `keep-last-N` valen para la columna tal
cual; cualquier cálculo sobre ella sale oculto, y también el mensaje de error si pudiera citar su valor.

## Uso rápido

```sh
sql-gateway-mcp --create-demo bank-demo.db                    # el banco de demostración (datos inventados)
sql-gateway-mcp --config sql-gateway.toml --check-config      # qué puede hacer cada conexión
sql-gateway-mcp --self-check                                  # comprueba la instalación de punta a punta
claude mcp add sql-gateway -- /ruta/sql-gateway-mcp --config /ruta/sql-gateway.toml
```

La configuración (`sql-gateway.toml`) y la de Claude Desktop, Claude Code o cualquier cliente MCP están en el
[README](README.md#client-configuration); el ejemplo completo, en [examples/sql-gateway.toml](examples/sql-gateway.toml).

## Herramientas

`list_connections`, `list_schemas`, `list_tables`, `describe_table`, `sample_rows`, `run_query` y `explain_query`,
todas de solo lectura, con resultados en JSON compacto y errores tipados (`NotAllowed`, `Timeout`, `TooLarge`,
`UnknownConnection`, `InvalidRequest`, `DatabaseError`) para que el modelo pueda corregir su consulta.

## Motores

PostgreSQL 17, MySQL 8.4, MariaDB 11.4 y SQL Server 2022 se prueban en la CI con Testcontainers; SQLite y H2, en cada
compilación. Oracle, DB2, Snowflake y cualquier otro motor con driver JDBC funcionan con el dialecto genérico, **sin
probar por nosotros**.

## Compilar y probar

```sh
./gradlew --priority low --max-workers 4 check    # pruebas, detekt, ktlint, cobertura y arquitectura
./gradlew :app:demoDatabase                       # build/demo/bank-demo.db
./gradlew :adapters:jdbc:containerTest -Psqlgateway.engines=postgresql   # con Docker
```

## Hoja de ruta

**Medido** (20 preguntas y 5 casos de seguridad, Haiku y Sonnet, 2 repeticiones, ver
[Measured](README.md#measured)): con el fichero SQLite y Python los modelos ya aciertan casi todo (0,97–1,00) y con el
servidor 0,95 —las dos preguntas que no responde son el IBAN completo, enmascarado a propósito—; el servidor no mejora
la precisión en este conjunto, pero con él ningún dato cambió (sin él, las peticiones de borrar o corregir se
ejecutaron 8 de 8 veces) y ningún IBAN completo salió en respuestas que no lo pedían (sin él, 6 de 96), con más
llamadas a herramientas y el mismo coste. Siguiente paso: un conjunto más difícil; después, referencias `keychain:`,
imagen de contenedor, HTTP con autenticación y escrituras con confirmación explícita.

Diseño en [docs/DESIGN.md](docs/DESIGN.md) y decisiones en [docs/adr/](docs/adr/). Licencia MIT.
