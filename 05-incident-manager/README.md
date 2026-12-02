# Proyecto 05: Gestor de incidencias en AWS (Spring Boot + PostgreSQL con ECS Fargate, RDS Multi-AZ y CI/CD)

## 📌 Visión general

Una **API REST en Java 21 / Spring Boot** para gestionar incidencias (crearlas, listarlas, consultarlas y cambiar su estado), empaquetada en un contenedor y desplegada en AWS con **ECS Fargate** detrás de un Application Load Balancer, con una base de datos **PostgreSQL en RDS Multi-AZ**. Es el primer proyecto del portfolio con una **aplicación real** y una **capa de datos**: los anteriores eran infraestructura web sin estado.

Toda la infraestructura (42 recursos) se crea con **Terraform**, las contraseñas se gestionan con **Secrets Manager**, la observabilidad con **CloudWatch + SNS**, y los despliegues los hace un pipeline de **GitHub Actions** que se autentica en AWS con **OIDC**, sin claves guardadas.

> **Estado:** el entorno está destruido para evitar costes (incluido el repositorio de ECR), así que la API ya no responde. Las evidencias de abajo son capturas del despliegue real y de las pruebas de fallo.

## 🏗️ Diagrama de arquitectura

![Diagrama de arquitectura](./capturas/00-architecture-diagram.png)

## 🔌 La aplicación

| Método | Ruta | Qué hace |
| :--- | :--- | :--- |
| `GET` | `/api/incidents` | Lista las incidencias |
| `POST` | `/api/incidents` | Crea una incidencia (con validación de los campos) |
| `GET` | `/api/incidents/{id}` | Consulta una incidencia |
| `PATCH` | `/api/incidents/{id}/status` | Cambia su estado (`OPEN`, `RESOLVED`…) |
| `GET` | `/actuator/health` | Estado de salud, usado por el balanceador |

Spring Data JPA con Hibernate, PostgreSQL como base de datos y registro de las operaciones relevantes (`Incident created id=… severity=…`), que luego se consultan en CloudWatch Logs.

## 🛠️ Servicios de AWS utilizados

| Capa | Servicios |
| :--- | :--- |
| **Red** | VPC, subredes públicas y privadas en 2 zonas, Internet Gateway, NAT Gateway, tablas de rutas |
| **Contenedores** | Amazon ECR, ECS Fargate (cluster, definición de tarea y servicio), Application Load Balancer y Target Group |
| **Datos y secretos** | RDS PostgreSQL 16 Multi-AZ, Secrets Manager (contraseña gestionada por RDS) |
| **Seguridad y acceso** | Security Groups encadenados, IAM (rol de ejecución y rol de tarea separados), OIDC con GitHub |
| **Observabilidad** | CloudWatch Logs, alarmas de CloudWatch, SNS (aviso por email) |
| **Infraestructura como código y CI/CD** | Terraform + proveedor `hashicorp/aws`, GitHub Actions |

## 🔒 Decisiones de diseño (el "porqué")

1. **La misma imagen en local y en AWS.** La aplicación lee su configuración de variables de entorno (`DB_URL`, `DB_USER`, `DB_PASSWORD`) con valores por defecto para desarrollo. Nada de AWS está escrito en el código.
2. **Imagen en dos fases y sin root.** El `Dockerfile` compila con Maven en una primera fase y copia solo el `.jar` a una imagen JRE; la aplicación corre con un usuario sin privilegios.
3. **Red en capas con security groups encadenados.** El balanceador vive en subredes públicas; las tareas y la base de datos, en privadas y sin IP pública. Cada grupo solo acepta tráfico **del anterior**:

| Security group | Dirección | Puerto | Origen / destino |
| :--- | :---: | :--- | :--- |
| `alb` | Entrada | TCP 80 | `0.0.0.0/0` |
| `app` | Entrada | TCP 8080 | solo `alb` |
| `db` | Entrada | TCP 5432 | solo `app` |

4. **La contraseña de la base de datos nunca pasa por el código ni por Terraform.** RDS la genera y la guarda en Secrets Manager (`manage_master_user_password = true`); ECS la inyecta en la tarea como variable `DB_PASSWORD` al arrancar. Así tampoco queda en el estado de Terraform.
5. **Dos roles de IAM con funciones distintas.** El **rol de ejecución** es el que usa ECS para descargar la imagen, escribir logs y leer **solo ese secreto**. El **rol de la tarea** es la identidad de la propia aplicación. Mezclarlos daría a la aplicación permisos que no necesita.
6. **RDS Multi-AZ.** Una réplica síncrona en otra zona y *failover* automático. Es más caro que una sola instancia, pero la prueba de fallo de abajo lo valida. La instancia no es pública, está cifrada y la conexión exige SSL (`sslmode=require`).
7. **Servicio ECS con 2 tareas repartidas en 2 zonas**, comprobación de salud en `/actuator/health`, un periodo de gracia de 120 s para el arranque de la JVM y *deployment circuit breaker* con **rollback automático** si una versión nueva no llega a estar sana.
8. **Alarmas pensadas para fallos sostenidos.** `UnHealthyHostCount > 0` durante 2 periodos seguidos y más de 5 errores 5xx en 5 minutos, ambas avisando por SNS. No saltan con un microcorte, que es lo que se vio en la prueba de failover (y es intencionado).
9. **Despliegue continuo con OIDC.** GitHub Actions no guarda ninguna clave de AWS: pide credenciales temporales a un rol de IAM que **solo puede asumir este repositorio, desde la rama `main`**, y con permisos mínimos (subir a ECR y actualizar el servicio). Cada imagen se etiqueta con el **identificador del commit**, para saber qué código corre en cada momento.
10. **Terraform y el pipeline no se pisan.** Terraform gestiona la infraestructura; el pipeline decide qué versión de la aplicación corre. Por eso el servicio ECS lleva `ignore_changes = [task_definition]`; sin él, un `terraform apply` revertiría el último despliegue.
11. **Nada sensible en Git.** El `.gitignore` excluye el estado (`*.tfstate`), `*.tfvars` (donde va el email de las alertas) y los planes (`*.tfplan`). El `.terraform.lock.hcl` sí se versiona.

## 📂 Estructura del código

| Archivo | Contenido |
| :--- | :--- |
| `src/` y `pom.xml` | Aplicación Spring Boot (controlador, entidad, repositorio y configuración) |
| `Dockerfile` | Imagen en dos fases, usuario sin privilegios |
| `terraform/versions.tf` | Versión de Terraform y del proveedor AWS |
| `terraform/variables.tf` | Variables de entrada (región, nombre del proyecto, etiqueta de la imagen, email de alertas) |
| `terraform/network.tf` | VPC, subredes, Internet Gateway, NAT Gateway y tablas de rutas |
| `terraform/security.tf` | Security groups y sus reglas |
| `terraform/database.tf` | RDS PostgreSQL Multi-AZ con contraseña gestionada |
| `terraform/alb.tf` | Balanceador, Target Group y listener |
| `terraform/iam.tf` | Rol de ejecución y rol de la tarea |
| `terraform/ecs.tf` | Cluster, definición de tarea, servicio y grupo de logs |
| `terraform/monitoring.tf` | Alarmas de CloudWatch y tema de SNS |
| `terraform/github-oidc.tf` | Proveedor OIDC de GitHub, rol de despliegue y su política |
| `terraform/outputs.tf` | URL del balanceador |
| `.github/workflows/deploy.yml` (en la raíz del repositorio) | Pipeline: construir, subir a ECR y desplegar en ECS |

### Variables

| Variable | Valor por defecto | Descripción |
| :--- | :--- | :--- |
| `region` | `eu-west-3` | Región de despliegue |
| `project` | `incident-manager` | Prefijo del nombre de los recursos |
| `image_tag` | `v1` | Etiqueta de la imagen inicial en ECR |
| `alert_email` | — (obligatoria) | Email que recibe los avisos de las alarmas; va en `terraform.tfvars`, que no se sube a Git |

## 🚀 Cómo ejecutarlo

### En local

```bash
docker run -d --name incidents-db -e POSTGRES_USER=incidents -e POSTGRES_PASSWORD=localpass \
  -e POSTGRES_DB=incidents -p 5440:5432 postgres:16
./mvnw spring-boot:run
```

### En AWS

Requisitos: Terraform (probado con 1.15.8), AWS CLI v2, Docker y una cuenta de AWS.

```bash
aws login                                   # credenciales temporales
aws ecr create-repository --repository-name incident-manager --region eu-west-3
# construir y subir la primera imagen (etiqueta v1) a ECR
cd terraform
echo 'alert_email = "tu@email.com"' > terraform.tfvars
terraform init
terraform plan
terraform apply                             # confirmar el email de SNS cuando llegue
# ...
terraform destroy                           # elimina los 42 recursos
aws ecr delete-repository --repository-name incident-manager --region eu-west-3 --force
```

El repositorio de ECR se crea **fuera de Terraform** porque la imagen tiene que existir antes de que ECS pueda arrancar tareas. Para el pipeline hay que guardar el ARN del rol de despliegue como secreto `AWS_ROLE_ARN` del repositorio de GitHub.

## 📸 Validación y evidencias

### 1. La API en local

| Listado | Registros de la aplicación | Validación de datos |
| :---: | :---: | :---: |
| ![Listado de incidencias en local](./capturas/05-api-local-listado.png) | ![Logs de la aplicación](./capturas/05-api-local-logs.png) | ![Validación en local](./capturas/05-api-local-validacion.png) |

### 2. Contenedor e imagen

| Contenedor en ejecución | Imagen construida |
| :---: | :---: |
| ![Contenedor funcionando](./capturas/05-contenedor-funcionando.png) | ![Imagen de Docker](./capturas/05-imagen-docker.png) |

### 3. Imagen en ECR y escaneo de vulnerabilidades

La imagen sube a ECR con escaneo al subir. En el manifiesto `amd64` el escaneo encontró **0 críticas, 37 altas y 49 medias**, procedentes de la imagen base (ver limitaciones).

![Imagen en ECR](./capturas/05-ecr-imagen.png)

![Resultado del escaneo](./capturas/05-ecr-escaneo.png)

### 4. La infraestructura en AWS

La API responde a través del balanceador:

![API a través del ALB](./capturas/05-alb-api-funcionando.png)

El servicio ECS con sus 2 tareas y el Target Group con los dos destinos sanos, uno en cada zona:

![Servicio ECS](./capturas/05-ecs-servicio.png)

![Target Group sano](./capturas/05-target-group-sano.png)

La base de datos en Multi-AZ, cifrada y no pública:

![RDS Multi-AZ](./capturas/05-rds-multiaz.png)

Mapa de recursos de la VPC y secreto de la base de datos (sin revelar su valor):

![Mapa de la VPC](./capturas/05-vpc-mapa.png)

![Secreto en Secrets Manager](./capturas/05-secrets-manager.png)

### 5. Observabilidad

Los registros de la aplicación llegan a CloudWatch Logs; las dos alarmas están en estado `OK` y la suscripción de SNS está confirmada:

![Logs en CloudWatch](./capturas/05-cloudwatch-logs.png)

![Alarmas de CloudWatch](./capturas/05-cloudwatch-alarmas.png)

![Suscripción de SNS](./capturas/05-sns-suscripcion.png)

### 6. Pipeline de despliegue

Ejecución completa del pipeline en verde (login por OIDC, construcción, subida a ECR y despliegue en ECS), y las imágenes que dejó en ECR, etiquetadas con el identificador de cada commit:

![Pipeline de GitHub Actions](./capturas/05-github-actions-ok.png)

![Imágenes en ECR etiquetadas por commit](./capturas/05-ecr-imagenes-pipeline.png)

## 🔥 Pruebas de fallo

### Prueba 1: failover forzado de la base de datos

Con la aplicación en marcha, lancé un script que consulta la API cada 5 segundos y forcé el *failover* de RDS con `aws rds reboot-db-instance --force-failover`.

| Hora (CET) | Qué ocurrió |
| :--- | :--- |
| 11:45:22 | Última respuesta correcta antes del corte |
| 11:45 | RDS registra: *failover started* → *DB instance restarted* → *Multi-AZ instance failover completed* |
| 11:45:31 – 11:45:58 | 4 consultas seguidas fallan (error o *timeout*; el script no los distingue) |
| 11:46:03 | La API vuelve a responder, **sin reiniciar nada a mano** |

![Eventos de RDS](./capturas/05-rds-eventos-failover.png)

![Recuperación observada desde la API](./capturas/05-failover-recuperacion.png)

**Resultado:** el corte percibido fue de unos **40 segundos**, y después la aplicación se reconectó sola. Las 3 incidencias seguían ahí.

**Matices:** las alarmas **no saltaron**, porque el corte fue más corto que las condiciones que definí (es lo esperado con ese diseño). Además, tras el failover `describe-db-instances` siguió mostrando `eu-west-3a` como zona principal; no sé explicarlo con certeza, así que me apoyo en los eventos de RDS y en la recuperación observada, no en ese campo. Simulé el fallo de la instancia, no el de **una zona completa**.

### Prueba 2: parar una tarea de ECS

Con el mismo script en marcha, paré una de las dos tareas con `aws ecs stop-task`.

| Hora (CET) | Qué ocurrió |
| :--- | :--- |
| 12:00 | ECS da de baja el destino de la tarea parada del Target Group y deja de enviarle tráfico |
| 12:00 | Lanza una tarea nueva y la registra en el Target Group |
| ~12:01 | El servicio vuelve a mostrar **2 en ejecución, 0 pendientes** |

![Tareas del servicio tras el reemplazo](./capturas/05-ecs-tarea-reemplazada.png)

![Eventos del servicio ECS](./capturas/05-ecs-eventos.png)

![Respuestas de la API durante la prueba](./capturas/05-ecs-bucle-ok.png)

**Resultado:** durante más de 5 minutos (11:59:49–12:05:17) la API respondió siempre y **no hubo ningún error**: la tarea que quedaba atendió todas las peticiones mientras ECS creaba la sustituta.

**Matices:** probé con una sola tarea y sin carga. No medí cómo se comporta con tráfico real.

## 🧠 Lecciones aprendidas

* **Un puerto "ocupado" puede ser otra base de datos.** En local, el PostgreSQL del contenedor rechazaba la contraseña porque en el 5432 de mi Windows respondía **otro PostgreSQL ya instalado**. La pista fue que el mensaje de error salía en español. Lo resolví mapeando el contenedor al puerto 5440.
* **OIDC con GitHub: el formato del `sub` cambió.** La primera ejecución del pipeline falló con `Not authorized to perform sts:AssumeRoleWithWebIdentity`. La política de confianza del rol parecía correcta, así que añadí un paso temporal que imprimía las *claims* del token. El `sub` real ya no era `repo:usuario/repo:ref:…`, sino que incluía los **identificadores numéricos** de la cuenta y del repositorio (`repo:usuario@id/repo@id:ref:…`). Actualicé la condición del rol y funcionó. Como efecto positivo, esos identificadores no cambian aunque se renombre el repositorio.
* **Dos herramientas sobre el mismo recurso generan *drift*.** Tras el primer despliegue del pipeline, `terraform plan` quería devolver el servicio a la revisión 1. Lo resolví con `ignore_changes` en la definición de tarea; el plan volvió a `No changes`.
* **Revisar el plan antes de aplicar.** Fui construyendo la infraestructura por fases (red, seguridad, base de datos, balanceador, ECS, monitorización) revisando cada `terraform plan`. Así sabía exactamente qué creaba cada `apply`.
* **La contraseña no tiene por qué pasar por tus manos.** Con `manage_master_user_password`, RDS la crea y la guarda en Secrets Manager; ni yo la conozco ni queda en el estado de Terraform.
* **Un pipeline verde no basta.** Comprobé el resultado de verdad: la revisión de la tarea cambió de 1 a 2 y la imagen pasó de `v1` a una etiqueta con el identificador de un commit que coincidía con `git log`.
* **Las alarmas se diseñan contra un escenario.** Las mías detectan fallos sostenidos y no saltaron durante el failover. Es coherente, pero conviene saberlo: un microcorte no avisa.
* **Revisar las capturas antes de publicarlas.** La consola muestra el número de cuenta en la cabecera, en la barra de direcciones y en muchos ARN. Las tapé antes de subirlas.

## 💰 Coste y limpieza

El entorno estuvo desplegado unas **3 horas** (de las 10:30 a las 13:35, hora de Madrid). Los recursos que cobran por hora son el **NAT Gateway**, el **balanceador**, la **base de datos Multi-AZ** y las **2 tareas de Fargate**. Mi estimación es de entre 0,15 y 0,20 € por hora, es decir, menos de 1 € en total; es una estimación, no la he contrastado con Cost Explorer.

Tras `terraform destroy` (42 recursos eliminados) comprobé con la CLI que no quedaba ningún NAT Gateway, balanceador, base de datos, IP elástica, cluster ni secreto, y borré aparte el repositorio de ECR, que estaba fuera de Terraform:

![Verificación tras terraform destroy](./capturas/05-destroy-verificacion.png)

## ⚖️ Limitaciones conocidas

| Limitación | Impacto | Qué haría en un entorno de producción |
| :--- | :--- | :--- |
| **Estado de Terraform local** | El `tfstate` vive en mi equipo: sin bloqueo ni copia compartida. | Backend remoto en S3 con bloqueo de estado. |
| **Un único NAT Gateway** | Si cae su zona, las tareas de la otra pierden la salida a Internet (la entrada por el ALB no se ve afectada). | Un NAT por zona. |
| **Solo HTTP** | El tráfico entre el usuario y el balanceador no va cifrado. | Dominio propio, certificado de ACM y listener HTTPS con redirección. |
| **`ddl-auto=update`** | Hibernate modifica el esquema al arrancar. Cómodo en un proyecto de demostración, arriesgado en producción. | Migraciones versionadas (Flyway o Liquibase). |
| **Sin instantánea final, sin protección contra borrado y con 1 día de copias** | Pensado para poder destruir el entorno, no para conservar datos. | Instantánea final, `deletion_protection` y más retención de copias. |
| **Imagen base con 37 vulnerabilidades altas** | Detectadas en un escaneo manual; el pipeline no escanea. | Imagen base más reducida, escaneo en el pipeline y fallo si hay críticas. |
| **Pipeline sin tests ni aprobación** | Despliega directamente cada cambio a `main`. | Tests automáticos, `terraform plan` en las pull requests y aprobación para producción. |
| **Sin política de ciclo de vida en ECR** | Cada despliegue añade unos 165 MB sin límite. | Regla que conserve solo las últimas N imágenes. |
| **Sin autoescalado ni prueba de carga** | Siempre 2 tareas; no sé cómo responde con tráfico real. | Escalado por CPU y prueba de carga. |
| **Alarmas limitadas** | Solo hosts no sanos y errores 5xx; ninguna de CPU, memoria o base de datos. | Alarmas de recursos y de la base de datos, y un panel de CloudWatch. |
| **API sin autenticación** | Cualquiera con la URL puede crear incidencias. | Autenticación (por ejemplo, JWT o Cognito). |
| **Todo el código Terraform en una carpeta, sin módulos** | Menos reutilizable. | Módulos para red, base de datos y servicio. |
| **El repositorio de ECR se crea con la CLI** | Un paso manual antes de `terraform apply`. | Crearlo con Terraform y arrancar el servicio con 0 tareas hasta subir la primera imagen. |
| **Pipeline apuntando a un entorno inexistente** | El rol y el secreto `AWS_ROLE_ARN` ya no existen en AWS. | Por eso el disparo automático del workflow está desactivado; se restablece al volver a desplegar. |

## 🔮 Roadmap

- [ ] Backend remoto del estado en S3 con bloqueo.
- [ ] HTTPS con dominio propio y certificado de ACM.
- [ ] Migraciones de base de datos con Flyway.
- [ ] Escaneo de la imagen y tests en el pipeline; `terraform plan` en las pull requests.
- [ ] Política de ciclo de vida en ECR.
- [ ] Autoescalado del servicio y prueba de carga.
- [ ] Alarmas de CPU, memoria y base de datos.
- [ ] Autenticación en la API.

## 🗂️ Estructura del repositorio

```
05-incident-manager/
├── README.md
├── Dockerfile
├── pom.xml
├── src/
├── capturas/
└── terraform/
    ├── .gitignore
    ├── .terraform.lock.hcl
    ├── versions.tf
    ├── variables.tf
    ├── network.tf
    ├── security.tf
    ├── database.tf
    ├── alb.tf
    ├── iam.tf
    ├── ecs.tf
    ├── monitoring.tf
    ├── github-oidc.tf
    └── outputs.tf
```
