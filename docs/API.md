# Contrato de API — BotiCompara (backend Spring Boot)

Este archivo es el acuerdo entre el backend, la web y el móvil.
**Si un endpoint cambia, se actualiza aquí primero** (por Pull Request) y se avisa al grupo.

- URL base local: `http://localhost:8080/api`
- Desde el emulador de Android: `http://10.0.2.2:8080/api`
- Formato: JSON, nombres de campos en `camelCase`
- Autenticación: header `Authorization: Bearer <token>` en todo lo que diga 🔒
- CORS: permitir `http://localhost:5173` (web React con Vite)

## Roles

| Rol | Quién | Usa |
|---|---|---|
| `COMPRADOR` | Usuario que busca medicamentos | App móvil |
| `DUENO_BOTICA` | Dueño de una botica | Web React |
| Administrador | Aprueba boticas | Panel Django (`/admin`), **no usa esta API** |

## Formato de error (igual en todos los endpoints)

```json
{
  "status": 400,
  "error": "Bad Request",
  "mensaje": "El RUC no es válido",
  "timestamp": "2026-10-05T21:30:00Z"
}
```

Algunos errores traen además un campo `codigo` (texto fijo en mayúsculas) para que la web y la app los reconozcan sin
comparar el `mensaje`. Hoy solo existe `CORREO_NO_VERIFICADO` (403 de `POST /auth/login`). Si no aplica, el campo no
viene en el JSON.

| Código | Cuándo |
|---|---|
| 400 | Datos inválidos (validación) |
| 401 | Sin token, token vencido o credenciales incorrectas |
| 403 | Rol sin permiso, botica no aprobada intentando crear productos o usar el asistente, acción no permitida por el estado de la botica, reseña sin una reserva entregada (H85), comprador sin el correo verificado intentando usar el asistente o reservar, o login con la contraseña correcta y el correo sin verificar (`codigo: CORREO_NO_VERIFICADO`) |
| 404 | Recurso no existe o no pertenece al usuario |
| 409 | Duplicado (correo ya registrado, o RUC de una botica ya aprobada), o conflicto con el estado actual: cambio de estado no permitido de una reserva o pedido, stock insuficiente, reserva activa repetida, reserva de un medicamento con receta retenida (H72) |
| 429 | Demasiados pedidos (`POST /chat`, `GET /boticas/validar-ruc`, `POST /auth/registro/codigo`, `POST /auth/registro/validar-ruc`, `POST /auth/verificacion/codigo`, `POST /auth/recuperar`) o demasiados intentos fallidos (`POST /auth/login`, SEC-05). Siempre con el header `Retry-After` (segundos) |
| 503, 504 | El asistente no está disponible o tardó demasiado (`POST /chat`). 503 también si no se pudo enviar el código de `POST /auth/registro/codigo` |

Única excepción al formato JSON: `GET /auth/verificar` (obsoleto) responde una página HTML (ver H20).

---

## 1. Autenticación

### POST /auth/google (H67)

Inicia sesión con Google o crea la cuenta si no existe. No requiere token.

**Body**

```json
{
   "idToken": "eyJhbGciOi..."
}
```

**Reglas**

- El token de Firebase se verifica en el servidor: emisor, audiencia, firma y `email_verified = true`. La audiencia es el proyecto configurado en `FIREBASE_PROJECT_ID` (`.env` y `.env.example`, por ejemplo `FIREBASE_PROJECT_ID=boticompara`).
- Si el `google_uid` ya existe, se inicia sesión con esa cuenta.
- Si no existe, se crea una cuenta solo con Google: `password_hash` nulo, rol `COMPRADOR` y `correo_verificado = true`, porque Google ya verificó el correo.
- `nombre`: el claim `name` del token. Si no viene, la parte del correo antes de la `@`.
- Si ya existe una cuenta con contraseña y ese mismo correo, **no** se vincula.
- Cuenta dada de baja: 403 "Tu cuenta fue dada de baja", solo después de verificar el token de Google.
- Cuenta suspendida: 403 con la fecha de fin. Como el token de Google ya verificó la identidad, el 403 se devuelve sin paso extra; es el equivalente a validar la contraseña en el login.

**Respuesta 200:** igual que `POST /auth/login`.

**Errores**

| Código | Cuándo | Mensaje |
|---|---|---|
| 400 | `idToken` vacío | "Falta el token de Google" |
| 401 | Token inválido, expirado, de otro emisor o audiencia, o correo sin verificar | "No pudimos verificar tu cuenta de Google" |
| 403 | Cuenta suspendida | "Tu cuenta está suspendida hasta el dd/MM/yyyy" (fecha en hora de Lima) |
| 403 | Cuenta dada de baja | "Tu cuenta fue dada de baja" |
| 409 | Ya existe una cuenta con contraseña y ese correo | "Ya existe una cuenta con este correo. Inicia sesión con tu contraseña" |

### Registro con el correo verificado — H1, H15, H20

Desde el 26/11/2026 la cuenta se crea **solo con el correo ya verificado**. Antes de crearla no se guarda nada en
`usuario` ni en `botica`: el código y el token viven en la tabla `codigo_correo` (`database/v9_verificacion_correo.sql`).
Lo único que el dueño puede dejar para después es la licencia (`POST /boticas/mia/licencia`). Google no cambia
(`POST /auth/google`: Google ya verificó el correo).

Pasos (web del dueño y app del comprador):

1. `POST /auth/registro/codigo` → llega un código de 6 dígitos al correo.
2. `POST /auth/registro/verificar` con el código → `tokenVerificacion`.
3. Solo el dueño: `POST /auth/registro/validar-ruc` con el token, para avisar mientras escribe el RUC (opcional).
4. `POST /auth/registro` con el token y todos los datos → 201 con la sesión (mismo JSON que el login).
5. Solo el dueño, cuando quiera: `POST /boticas/mia/licencia` con el token de la sesión.

Ya no hay forma de crear una cuenta con contraseña sin verificar: `POST /auth/registro` sin `tokenVerificacion` da 400.

### `POST /auth/registro/codigo` — H20
Envía un código de 6 dígitos al correo para empezar el registro. No requiere token.
```json
// Request
{ "correo": "carlos@boticompara.nissidev.dev" }
```
```json
// 200 OK
{ "mensaje": "Te enviamos un código a tu correo. Vence en 15 minutos" }
```
- Solo se usa el `correo` (en minúsculas y sin espacios). **No se pide el nombre:** el correo sale hacia una dirección
  que todavía nadie verificó, y no debe llevar texto que escriba quien pide el código (evita usar BotiCompara para
  mandar mensajes a terceros). Si la web o la app envían `nombre`, se ignora.
- El código vence a los **15 minutos**, se invalida tras **5 intentos fallidos** y solo sirve una vez. Pedir un código
  nuevo anula el anterior de ese correo (y el `tokenVerificacion` que hubiera dado).
- El correo sale con el mismo remitente que los demás (`MAIL_FROM`). Si el envío falla, o el backend no tiene correo
  configurado (`MAIL_HOST` vacío) → 503 "No pudimos enviar el correo. Intenta en unos minutos", y ese intento no cuenta
  en los límites. El código nunca se escribe en el log; en local se prueba con Mailpit (ver `docs/registro-verificado-local.md`).

**Límites** (cada código es un correo, y el plan da 100 envíos al día):
- **Por correo:** como mínimo **60 s** entre un código y el siguiente, y como máximo **5 códigos por hora**. Al pasarlo
  → 429 con `Retry-After` y el mensaje "Espera un momento antes de pedir otro código" (60 s) o "Pediste demasiados
  códigos para este correo. Intenta más tarde" (por hora). Se cuenta en la base, así que no se reinicia con el backend.
- **Por IP:** como máximo **5 códigos por hora** (`auth.limite.registro-por-ip-hora`, el mismo valor que tenía el
  registro). Solo cuentan los códigos enviados: un 400, 409 o 429 por correo no gastan. Al pasarlo → 429 con
  `Retry-After` y el mensaje "Hiciste demasiados registros desde esta conexión. Intenta más tarde". La IP se toma igual
  que en el login.

Errores: 400 (falta `correo` o no tiene formato válido), 409 "El correo ya está registrado" (también si es una cuenta de
Google; igual que antes, el registro revela si un correo existe), 429 (límites), 503 (no se pudo enviar el correo).

### `POST /auth/registro/verificar` — H20
```json
// Request
{ "correo": "carlos@boticompara.nissidev.dev", "codigo": "483920" }
```
```json
// 200 OK
{ "tokenVerificacion": "9f2c4e...(64 caracteres hexadecimales)" }
```
- Si el código es correcto, vigente y no usado, queda usado y se entrega un `tokenVerificacion` que **vence a los
  30 minutos** y **sirve para crear una sola cuenta**. En la base solo se guarda su hash (HMAC-SHA256), nunca el token.
- Cada código incorrecto suma un intento; al **quinto** queda invalidado y hay que pedir otro.
- **400 con un único mensaje** para todo lo que no sea un código válido (no existe, vencido, ya usado, invalidado por
  intentos o reemplazado por otro): "El código no es válido o venció. Pide uno nuevo".

Errores: 400 (faltan campos, el código no tiene 6 dígitos, o el mensaje de arriba).

### `POST /auth/registro/validar-ruc` — H2
Para que la web valide el RUC **antes** de que exista la cuenta. Hace lo mismo que `GET /boticas/validar-ruc/{ruc}` y
responde el mismo JSON (ver sección 3), pero en lugar de la sesión del dueño pide el `tokenVerificacion` vigente.
Va por `POST` para que el token no quede en la URL ni en los logs. **No gasta el token.**
```json
// Request
{ "tokenVerificacion": "9f2c4e...", "ruc": "20601234565" }
```
- **Límites de SUNAT:** los mismos de `validar-ruc`, pero contados **por token** en lugar de por usuario: 5 consultas
  por hora por token (`ruc.limite.por-usuario-hora`) → 429 "Consultaste demasiados RUC. Espera un momento y vuelve a
  intentar", y el **tope global de 10 por día** compartido con todo lo demás. La caché de 24 h y los RUC mal escritos
  no gastan. Conseguir otro token exige otro código por correo (con sus propios límites), y aunque alguien junte muchos
  tokens, el tope global sigue protegiendo la cuota de Decolecta.
- Si el token no existe, venció o ya se usó → 400 "Tu verificación del correo venció. Vuelve a pedir un código".

Errores: 400 (faltan campos o token inválido), 429 (límite por token).

### `POST /auth/registro` — H1, H15, H20
Crea la cuenta con el correo ya verificado. **Exige `tokenVerificacion`**, y el `correo` debe ser el mismo que se
verificó.
```json
// Request — comprador
{
  "tokenVerificacion": "9f2c4e...",
  "nombre": "Carlos Ramírez",
  "correo": "carlos@boticompara.nissidev.dev",
  "password": "Boti2026!",
  "telefono": "954321098",
  "rol": "COMPRADOR"
}
```
```json
// Request — dueño: la botica va en el mismo cuerpo (mismos campos que POST /boticas)
{
  "tokenVerificacion": "9f2c4e...",
  "nombre": "Rosa Quispe",
  "correo": "rosa@boticompara.nissidev.dev",
  "password": "Boti2026!",
  "telefono": "987654321",
  "rol": "DUENO_BOTICA",
  "botica": {
    "nombreComercial": "Botica Salud Total",
    "ruc": "20601234565",
    "razonSocial": "Salud Total Farma S.A.C.",
    "direccion": "Av. Lima Sur 450",
    "distrito": "Lurigancho-Chosica",
    "telefono": "014567890",
    "latitud": -11.942500,
    "longitud": -76.699000
  }
}
```
```json
// 201 Created — el mismo JSON que POST /auth/login (la sesión ya queda abierta)
{
  "token": "eyJhbGciOiJIUzI1NiJ9...",
  "tipo": "Bearer",
  "usuario": { "id": 4, "nombre": "Carlos Ramírez", "correo": "carlos@boticompara.nissidev.dev", "rol": "COMPRADOR" }
}
```
- Validaciones de la cuenta: `nombre` obligatorio (máx. 100), correo con formato válido, password de 8 a 72
  caracteres, `rol` = `COMPRADOR` o `DUENO_BOTICA`. Nunca se piden datos de salud (H21).
- `COMPRADOR`: no lleva `botica` (si la trae → 400 "Un comprador no registra botica"). Se crea con
  `correoVerificado = true`.
- `DUENO_BOTICA`: `botica` es **obligatoria** (si falta → 400 "Faltan los datos de la botica"), con las mismas
  validaciones y reglas que `POST /boticas`: RUC válido y consultado en SUNAT (H2), el 409 de A5 (RUC de una botica ya
  `APROBADO`), el titular de un RUC `10` o `15` (A7, con el `nombre` de este mismo cuerpo) y las coordenadas (H3).
  La consulta a SUNAT cuenta en los límites **por token** (ver `validar-ruc` de arriba) y en el tope global; pasado un
  límite se usa la validación local, igual que en `POST /boticas`.
- **Una sola transacción:** cuenta y botica (`PENDIENTE`, sin licencia) se guardan juntas. Si la botica falla, no se
  crea la cuenta y **el token sigue sirviendo** (mientras no venza) para corregir los datos y volver a enviar.
- El token se gasta solo cuando la cuenta se crea. Dos envíos a la vez con el mismo token: uno crea la cuenta y el otro
  recibe 400.
- Ya no se envía ningún correo al registrarse (el enlace de H20 se reemplazó por el código), así que este endpoint ya no
  tiene límite por IP: el límite está en `POST /auth/registro/codigo`.

Errores: 400 (validación; falta `tokenVerificacion`; token inválido, vencido, ya usado o de otro correo → "Tu
verificación del correo venció. Vuelve a pedir un código"; botica faltante o sobrante; reglas del RUC; A7;
coordenadas), 409 (correo ya registrado; RUC de una botica aprobada).

### Cuentas que ya existían sin verificar — H20
Las cuentas con contraseña creadas antes de este cambio pueden tener `correoVerificado = false`. Desde ahora el login se
lo exige (ver `POST /auth/login`, 403 `CORREO_NO_VERIFICADO`), y estos dos endpoints permiten verificarlo sin quedar
bloqueado. Sirven igual para compradores y dueños.

#### `POST /auth/verificacion/codigo`
```json
// Request
{ "correo": "lucia@boticompara.nissidev.dev" }
```
```json
// 200 OK — siempre, exista o no la cuenta
{ "mensaje": "Si el correo tiene una cuenta sin verificar, te enviamos un código" }
```
- Solo se envía el código si el correo es de una cuenta activa, con contraseña y sin verificar. Mismo código de 6
  dígitos, 15 minutos y 5 intentos que en el registro.
- **Siempre 200**, para no revelar qué correos existen ni cuáles están verificados. Por correo, si pasó menos de 60 s
  desde el último código o ya se enviaron 5 en la hora, no se envía otro (y la respuesta sigue siendo 200).
- **Por IP:** como máximo 5 solicitudes por hora (`auth.limite.verificacion-por-ip-hora`). Cuentan todas, exista o no
  el correo, como en `POST /auth/recuperar`. Al pasarlo → 429 con `Retry-After` y el mensaje "Hiciste demasiadas
  solicitudes desde esta conexión. Intenta más tarde".

Errores: 400 (falta `correo`), 429 (límite por IP).

#### `POST /auth/verificacion/confirmar`
```json
// Request
{ "correo": "lucia@boticompara.nissidev.dev", "codigo": "483920" }
```
```json
// 200 OK
{ "mensaje": "Correo verificado. Ya puedes iniciar sesión" }
```
Marca `correoVerificado = true`. No abre sesión: la web o la app repiten `POST /auth/login` con la contraseña que el
usuario acaba de escribir. Mismas reglas de intentos que `POST /auth/registro/verificar`.
Errores: 400 (faltan campos, código sin 6 dígitos, o "El código no es válido o venció. Pide uno nuevo" para cualquier
código que no sirva, exista o no la cuenta).

Además, restablecer la contraseña con el código de `POST /auth/recuperar` también deja el correo verificado: ese código
llegó al mismo correo.

### `POST /auth/login` — H18
```json
// Request
{ "correo": "carlos@boticompara.nissidev.dev", "password": "Boti2026!" }
```
```json
// 200 OK
{
  "token": "eyJhbGciOiJIUzI1NiJ9...",
  "tipo": "Bearer",
  "usuario": { "id": 4, "nombre": "Carlos Ramírez", "correo": "carlos@boticompara.nissidev.dev", "rol": "COMPRADOR" }
}
```
El token dura 24 h. Errores:

- **400:** falta `correo` o `password`, o vienen vacíos (S4-13). Mensaje "El correo es obligatorio" o "La contraseña es obligatoria" (los dos, separados por "; ", si faltan ambos). No cuenta como intento fallido.
- **401:** correo o contraseña incorrectos, o cuenta sin contraseña (creada con Google). Es el mismo mensaje en todos los casos, para no revelar qué correos existen.
- **403:** cuenta dada de baja o suspendida, **solo si la contraseña es correcta**. Responde "Tu cuenta fue dada de baja" o "Tu cuenta está suspendida hasta el dd/MM/yyyy" (fecha en hora de Lima). Sin contraseña correcta no se revela el estado de la cuenta.
- **403 `CORREO_NO_VERIFICADO`** (H20): la contraseña es correcta, la cuenta está activa y no suspendida, pero el correo no está verificado (cuentas creadas antes del registro con código). Es el único error que trae el campo `codigo`, para que la web y la app lo reconozcan sin comparar textos:
  ```json
  { "status": 403, "error": "Forbidden", "mensaje": "Verifica tu correo para entrar", "codigo": "CORREO_NO_VERIFICADO", "timestamp": "2026-11-26T21:30:00Z" }
  ```
  La web o la app llevan al usuario a `POST /auth/verificacion/codigo` y `POST /auth/verificacion/confirmar` (arriba), y luego repiten el login. No cuenta como intento fallido.
- **429:** demasiados intentos fallidos. Se cuenta por correo e IP: 5 contraseñas incorrectas en 15 minutos bloquean nuevos intentos de ese correo desde esa IP durante 15 minutos. Responde con el header `Retry-After` (segundos restantes) y el mensaje "Demasiados intentos fallidos. Espera 15 minutos". Un login correcto limpia el contador de ese correo e IP.

En Render la IP se toma de la cabecera `CF-Connecting-IP`, que pone Cloudflare con la IP real del cliente (`SERVER_TOMCAT_REMOTEIP_REMOTEIPHEADER`, ver `docs/despliegue/render.md`, sección 7). Sin proxy, por ejemplo en local, se usa la IP de conexión.
Una sesión ya abierta sigue funcionando hasta que el token venza o la cuenta quede dada de baja o suspendida: en ese caso, cada petición responde 401 y la app debe cerrar sesión. Al volver a entrar, el login da el 403 correspondiente.

### `POST /auth/recuperar` — H17
Inicia la recuperación de contraseña. **Siempre responde 200**, exista o no el correo, para no revelar qué correos están registrados.
```json
// Request
{ "correo": "carlos@boticompara.nissidev.dev" }
```
```json
// 200 OK
{ "mensaje": "Si el correo está registrado, te enviamos las instrucciones para restablecer tu contraseña" }
```
Si el correo existe, se envía un mensaje con un código de 6 dígitos. El código vence a los 15 minutos, solo sirve una vez y se invalida tras 5 intentos fallidos. Si ya se pidió uno hace menos de un minuto, no se envía otro (la respuesta sigue siendo 200). Tampoco se genera otro código si ya se generaron 3 en la última hora (la respuesta también es 200).

**Límite por IP:** como máximo 5 solicitudes por hora desde la misma IP (`auth.limite.recuperar-por-ip-hora`). El límite por correo de arriba no evita que alguien pida códigos para muchas cuentas distintas y gaste los 100 correos del día. Cuentan todas las solicitudes, exista o no el correo, así el 429 no revela qué correos están registrados. Al pasarlo → 429 con el header `Retry-After` y el mensaje "Hiciste demasiadas solicitudes desde esta conexión. Intenta más tarde".
Errores: 400 (falta el campo `correo`), 429 (límite por IP).

### `POST /auth/restablecer` — H17
```json
// Request
{ "correo": "carlos@boticompara.nissidev.dev", "token": "483920", "password": "NuevaClave2026!" }
```
```json
// 200 OK
{ "mensaje": "Contraseña actualizada" }
```
El código de 6 dígitos no es único entre usuarios, por eso se envía junto con el `correo`. Cada intento con un código incorrecto se cuenta; al quinto, el código queda invalidado y hay que pedir uno nuevo con `POST /auth/recuperar`. Al restablecer, los demás códigos pendientes de ese usuario quedan invalidados.
Errores: 400 (código inválido, vencido, ya usado o invalidado; o password de menos de 8 caracteres). El mensaje es el mismo en todos los casos de código inválido, para no revelar si el correo existe.

### `GET /auth/verificar?token=...` — H20 (obsoleto)
Era el enlace que llegaba por correo al registrarse. **Ya no se envía**: el registro usa el código de 6 dígitos. Sigue
funcionando solo para los enlaces que ya se enviaron (vencen a las 48 horas de enviados), así nadie que tenga uno en su
bandeja queda a medias. No requiere sesión. **Responde una página HTML, no JSON**.
- 200: página "Correo verificado". Marca `correoVerificado = true`.
- 400: página "El enlace no es válido o ya venció".

Se puede retirar en un PR posterior, cuando hayan pasado 48 horas desde el despliegue de este cambio.

---

## 2. Perfil

### `GET /usuarios/me` 🔒 — H16
```json
// 200 OK
{ "id": 4, "nombre": "Carlos Ramírez", "correo": "carlos@boticompara.nissidev.dev",
  "telefono": "954321098", "direccion": "Av. Lima 123, Chosica", "rol": "COMPRADOR",
  "correoVerificado": true, "notificacionesPrecio": true }
```
`correoVerificado` (D5): `true` si el correo está verificado (H20). Toda cuenta nueva nace verificada (código en el registro o Google). Las cuentas antiguas con `false` no pueden iniciar sesión hasta verificarlo (403 `CORREO_NO_VERIFICADO` del login).
`notificacionesPrecio` (H66): `true` si el usuario quiere recibir alertas de baja de precio. Por defecto `true`.

### `PUT /usuarios/me` 🔒 — H16
```json
// Request (el correo y el rol NO se editan aquí)
{ "nombre": "Carlos Ramírez", "telefono": "999888777", "direccion": "Jr. Ayacucho 45" }
```
Respuesta: 200 con el perfil completo actualizado (mismo formato que `GET /usuarios/me`, incluidos `correoVerificado` y `notificacionesPrecio`).
`notificacionesPrecio` **no** se cambia aquí, sino en `PUT /usuarios/me/notificaciones`.

### `PUT /usuarios/me/notificaciones` 🔒 — H66
```json
// Request
{ "notificacionesPrecio": false }
```
Respuesta: 200 con el perfil completo (mismo formato que `GET /usuarios/me`).
Con `false` no se crean alertas de baja de precio ni se envían sus correos; las alertas que ya tiene se conservan.
Con `true` vuelven a crearse desde la siguiente baja de precio (no se recuperan las de mientras estuvo apagado).
Errores: 400 (falta `notificacionesPrecio` o no es booleano), 401 (sin token).

### `DELETE /usuarios/me` 🔒 — H19
Elimina la cuenta del usuario logueado. Los datos se **anonimizan**, no se borra la fila:
- `nombre` pasa a `"Usuario eliminado"` y `correo` a `eliminado-{id}@boticompara.local`.
- `telefono` y `direccion` quedan en `null`, la contraseña deja de servir y `activo = false`.
- Si es dueño de botica, todos sus productos pasan a `activo = false` (dejan de aparecer en las búsquedas).
- Si es dueño de botica, su botica pasa a `RECHAZADO` con el motivo "Cuenta eliminada por el dueño" (si ya estaba
  `RECHAZADO`, se deja como está). Así el RUC queda libre para otra cuenta (A5).
- Si es dueño de botica, sus reservas activas (`PENDIENTE`, `CONFIRMADA` y `LISTA`) pasan a `RECHAZADA` con el motivo
  "La botica dejó de atender en BotiCompara", y cada comprador recibe el correo de rechazo de siempre (H83).
- Si es comprador, sus reservas activas (`PENDIENTE`, `CONFIRMADA` y `LISTA`) pasan a `CANCELADA` (liberan las
  unidades), igual que con `PATCH /reservas/{id}/cancelar`: el dueño de cada botica recibe la notificación
  `RESERVA_CANCELADA` (H103), sin datos del comprador.
- Todo lo anterior se guarda en la misma transacción; los correos y las notificaciones salen después de confirmarla.
- Se borran todos sus favoritos (D1).
- Se borran todas sus alertas de precio (H59).

Respuesta: 204 sin cuerpo. El token usado deja de ser válido (las siguientes llamadas responden 401).

---

## 3. Botica (rol `DUENO_BOTICA`)

### `GET /boticas/validar-ruc/{ruc}` 🔒 — H2
Requiere sesión de `DUENO_BOTICA`: sin token → 401; con otro rol → 403. La web lo usa al corregir la botica, cuando la cuenta ya existe. Durante el registro, cuando la cuenta todavía no existe, se usa `POST /auth/registro/validar-ruc` con el `tokenVerificacion` (sección 1).

Primero valida el formato y el dígito verificador. Si pasan, consulta el RUC en SUNAT (servicio Decolecta) para obtener la razón social, el estado y la condición. La web lo usa para avisar mientras se escribe y para mostrar la razón social.
```json
// 200 OK — consultado en SUNAT
{ "ruc": "20601234565", "valido": true, "mensaje": "RUC válido",
  "razonSocial": "SALUD TOTAL FARMA S.A.C.", "estado": "ACTIVO", "condicion": "HABIDO", "fuente": "SUNAT",
  "direccion": "AV. LIMA SUR NRO. 450", "distrito": "LURIGANCHO" }
```
```json
// 200 OK — SUNAT no respondió: solo validación local
{ "ruc": "20601234565", "valido": true, "mensaje": "RUC válido (no se pudo consultar SUNAT)",
  "razonSocial": null, "estado": null, "condicion": null, "fuente": "LOCAL",
  "direccion": null, "distrito": null }
```
`valido` es `false`, con el motivo en `mensaje`, si el formato o el dígito verificador son incorrectos (no se consulta SUNAT), si el RUC no existe en SUNAT, o si `estado` no es `ACTIVO` o `condicion` no es `HABIDO`.

- `fuente`: `SUNAT` si se consultó; `LOCAL` si solo se validó el formato (RUC mal escrito, o SUNAT no respondió en 5 s o falló).
- `direccion` y `distrito`: domicilio **fiscal** que figura en SUNAT, no necesariamente el local de la botica. Son opcionales: `null` si SUNAT no los da o si `fuente` es `LOCAL`. La web los usa solo como sugerencia; `POST` y `PUT /boticas` siguen guardando la dirección que envía el dueño.
- Cada consulta a SUNAT se guarda 24 h en memoria. Una respuesta tomada de esa caché no cuenta en los límites de abajo.

**Límites de consultas a SUNAT** (Decolecta da 100 consultas al mes). Cuentan solo las consultas que de verdad llegan a Decolecta: no cuentan las respuestas de la caché ni los RUC que fallan la validación local. Son los mismos contadores para `validar-ruc`, `POST /boticas` y `PUT /boticas/mia`:
- **Por usuario:** 5 consultas por hora (`ruc.limite.por-usuario-hora`). En `validar-ruc`, al pasarlo → 429 con el header `Retry-After` y el mensaje "Consultaste demasiados RUC. Espera un momento y vuelve a intentar". En `POST /boticas` y `PUT /boticas/mia` no hay 429: se usa la validación local, igual que si SUNAT no respondiera, para no dejar al dueño sin poder registrar su botica.
- **Global, por backend:** 10 consultas por día entre todos los usuarios (`ruc.limite.global-por-dia`), con el día de Lima. Al llegar al tope no se consulta SUNAT: se responde con la validación local (`fuente: LOCAL`, "RUC válido (no se pudo consultar SUNAT)"), igual que cuando el proveedor falla. Con 10 al día, un abuso no puede gastar más del 10 % de la cuota del mes en un día.
- Primero se revisa el límite por usuario y después el global. Una consulta rechazada por cualquiera de los dos no cuenta en ninguno.
- Los contadores están en memoria: se reinician a medianoche de Lima y cuando el backend se reinicia.

Errores: 401 (sin token), 403 (el rol no es `DUENO_BOTICA`), 429 (límite por usuario).

**Algoritmo del dígito verificador:**
1. 11 dígitos numéricos; los 2 primeros deben ser `10`, `15`, `17` o `20`.
2. Multiplicar los primeros 10 dígitos por los pesos `5, 4, 3, 2, 7, 6, 5, 4, 3, 2` y sumar.
3. `resto = 11 - (suma % 11)`; si `resto == 10` → `0`; si `resto == 11` → `1`.
4. El resultado debe ser igual al dígito 11.

### `POST /boticas` 🔒 — H1, H2, H3
Registra la botica del dueño logueado. Queda en estado `PENDIENTE`. Los dueños nuevos ya la registran dentro de `POST /auth/registro` (sección 1); este endpoint queda para las cuentas de dueño que ya existían sin botica.
El RUC se verifica igual que en `validar-ruc` y la consulta a SUNAT cuenta en los mismos límites (ver arriba). Si SUNAT responde, se guarda su razón social (reemplaza la enviada); si no responde o se llegó a un límite, se guarda la enviada.
```json
// Request
{
  "nombreComercial": "Botica Salud Total",
  "ruc": "20601234565",
  "razonSocial": "Salud Total Farma S.A.C.",
  "direccion": "Av. Lima Sur 450",
  "distrito": "Lurigancho-Chosica",
  "telefono": "014567890",
  "latitud": -11.942500,
  "longitud": -76.699000
}
```
```json
// 201 Created
{ "id": 1, "nombreComercial": "Botica Salud Total", "ruc": "20601234565",
  "razonSocial": "SALUD TOTAL FARMA S.A.C.", "estado": "PENDIENTE" }
```
`latitud` y `longitud` son opcionales (H3), pero si se envía una hay que enviar la otra. Rangos: latitud entre -90 y 90, longitud entre -180 y 180, hasta 6 decimales.

**El RUC solo se reserva al aprobar la botica (A5).** Varias cuentas pueden tener solicitudes `PENDIENTE` (o `RECHAZADO`) con el mismo RUC; el 409 "El RUC ya está registrado" sale solo si ya hay una botica `APROBADO` con ese RUC. Así, quien registre el RUC de una botica real no la deja sin poder registrarse. Cuando el administrador aprueba una de esas solicitudes, las demás `PENDIENTE` con el mismo RUC pasan a `RECHAZADO` con el motivo "Otra cuenta acreditó la licencia de este RUC" (y su dueño recibe el correo de rechazo). En la BD lo asegura un índice único parcial (`uq_botica_ruc_aprobado`: `ruc` único donde `estado = 'APROBADO'`).

**RUC de persona natural (A7).** Si el RUC empieza con `10` o `15` y SUNAT devolvió el nombre del titular (`razonSocial`), cada palabra del nombre de la cuenta (`nombre` del usuario) debe aparecer en ese nombre, sin importar tildes, mayúsculas ni orden. Si no → 400 "Este RUC pertenece a una persona: la cuenta debe estar a nombre del titular del RUC". El mensaje no repite el nombre que da SUNAT (S4-06). Ejemplo: cuenta "Rosa Quispe" y SUNAT "QUISPE MAMANI ROSA" → pasa; cuenta "Jorge Mendoza" con ese RUC → 400. Si SUNAT no respondió o se llegó a un límite de consultas (`fuente: LOCAL`), no se bloquea. Los RUC `20` y `17` (empresas y otros) no se revisan. Para corregirlo, el dueño cambia su nombre en el perfil (`PUT /usuarios/me`) o usa el RUC de su empresa.

Errores: 400 (RUC inválido, inexistente en SUNAT, que no está `ACTIVO` o no está `HABIDO`; RUC de persona que no está a nombre de la cuenta; coordenadas inválidas o incompletas), 409 (el RUC ya pertenece a una botica aprobada, o el dueño ya tiene botica).

### `GET /boticas/mia` 🔒 — H5
```json
// 200 OK
{
  "id": 1,
  "nombreComercial": "Botica Salud Total",
  "ruc": "20601234565",
  "razonSocial": "Salud Total Farma S.A.C.",
  "direccion": "Av. Lima Sur 450",
  "distrito": "Lurigancho-Chosica",
  "telefono": "014567890",
  "latitud": -11.942500,
  "longitud": -76.699000,
  "tieneLicencia": true,
  "estado": "RECHAZADO",
  "motivoRechazo": "La dirección no coincide con la ficha RUC"
}
```
`motivoRechazo` es `null` salvo cuando el estado es `RECHAZADO`. `latitud` y `longitud` son `null` si no se registraron. `tieneLicencia` indica si ya se subió el documento de licencia (H4); la ruta del archivo no se expone. Error: 404 si el dueño todavía no registró botica.

### `PUT /boticas/mia` 🔒 — H7
Corrige y reenvía una solicitud rechazada. **Solo se permite si el estado es `RECHAZADO`.** Al guardar, la botica vuelve a `PENDIENTE` y `motivoRechazo` se borra. La licencia ya subida se conserva.
Cuerpo igual al de `POST /boticas` (incluye `latitud` y `longitud` opcionales). El RUC se verifica en SUNAT con las mismas reglas, incluida la del titular de un RUC `10` o `15` (A7), y con los mismos límites de consultas (por usuario y global; ver `validar-ruc`). El 409 sale con la misma regla de A5: solo si otra botica `APROBADO` tiene ese RUC (también si es el mismo RUC que ya tenía la solicitud).
Respuesta: 200 con el mismo formato que `GET /boticas/mia` (con `estado: "PENDIENTE"` y `motivoRechazo: null`).
Errores: 400 (datos inválidos o RUC de persona que no está a nombre de la cuenta), 403 (el estado no es `RECHAZADO`), 404 (no tiene botica), 409 (el RUC pertenece a una botica aprobada).

### `POST /boticas/mia/licencia` 🔒 — H4
Sube la licencia de funcionamiento. Es `multipart/form-data` con un campo `archivo`.
- Formatos: PDF, JPG o PNG (se verifica el contenido, no solo la extensión).
- Tamaño máximo: 5 MB.
- Subir otro archivo reemplaza el anterior.
- **Solo si la botica está `PENDIENTE` o `RECHAZADO`.** Una botica `APROBADO` ya no puede cambiar su licencia: el
  administrador aprobó ese documento.

El archivo se guarda en Supabase Storage (bucket privado) y la ruta queda en `licencia_url`.
```json
// 200 OK
{ "tieneLicencia": true, "mensaje": "Licencia cargada correctamente" }
```
Errores: 400 (falta el archivo, formato no permitido o más de 5 MB), 404 (no tiene botica), 409 "La licencia de una botica aprobada no se puede cambiar" (la botica está `APROBADO`).

---

## 4. Catálogo (rol `DUENO_BOTICA`, solo sobre su propia botica)

Para crear productos la botica debe estar `APROBADO`; si no → 403.

### `GET /boticas/mia/productos?q=texto&stockBajo=true` 🔒 — H13, H14, H12
Sin `q` lista todo el catálogo activo; con `q` filtra por nombre comercial o principio activo (sin distinguir mayúsculas).
Con `stockBajo=true` devuelve solo los productos con `stock <= stockMinimo` (H12); se puede combinar con `q`.
```json
// 200 OK
[
  { "id": 1, "nombreComercial": "Panadol", "principioActivo": "Paracetamol",
    "presentacion": "Tableta 500 mg x 10", "precio": 8.50, "stock": 40, "stockMinimo": 5,
    "medicamentoId": 12 }
]
```
`medicamentoId` es `null` si el producto no está enlazado al catálogo maestro (H31).

### `GET /medicamentos?q=texto` 🔒 — H31
Busca en el catálogo maestro para el selector de la web al crear o editar un producto. `q` (mínimo 2 caracteres) se busca en el nombre comercial y en el principio activo, sin distinguir mayúsculas. Devuelve hasta 20 medicamentos, sin los ocultos, ordenados por nombre comercial.
```json
// 200 OK
[
  { "id": 12, "nombreComercial": "Panadol", "principioActivo": "Paracetamol",
    "presentacion": "Tableta", "concentracion": "500 mg" }
]
```
`concentracion` es `null` si no está registrada. Sin resultados → `200` con `[]`.
Errores: 400 (`q` de menos de 2 caracteres).

### `POST /productos` 🔒 — H8
```json
// Request
{ "nombreComercial": "Panadol", "principioActivo": "Paracetamol",
  "presentacion": "Tableta 500 mg x 10", "precio": 8.50, "stock": 40, "stockMinimo": 5,
  "medicamentoId": 12 }
```
Respuesta: 201 con el producto creado. Validaciones: `precio > 0`, `stock >= 0`, textos obligatorios. `stockMinimo` es opcional y debe ser `>= 0`: al crear queda en 5 si no se envía, y al editar con `PUT` se conserva el valor actual.
`medicamentoId` es opcional (H31): enlaza el producto con un medicamento del catálogo maestro, elegido con `GET /medicamentos`. Si el medicamento no existe o está oculto → 400.
**Regla D2:** mientras el producto esté enlazado, su `principioActivo` es el del medicamento. Al enlazar (en `POST` o `PUT` con `medicamentoId`) y también en un `PUT` sin `medicamentoId` sobre un producto ya enlazado, el backend guarda el nombre del principio activo del medicamento e ignora el texto enviado; la respuesta devuelve ese valor. Al quitar el enlace con `DELETE /productos/{id}/medicamento`, el producto conserva ese texto, y desde entonces se usa el que envía la web.

### `PUT /productos/{id}` 🔒 — H9
Mismo cuerpo que el POST. Si no se envía `medicamentoId`, se conserva el enlace actual (H31); para quitarlo se usa `DELETE /productos/{id}/medicamento` (enviar `null` no lo borra). Respuesta: 200 con el producto actualizado. 404 si no es de su botica.

**Stock comprometido (H79, H80):** el `stock` nuevo no puede quedar por debajo de las **unidades comprometidas** del producto (suma de `cantidad` de sus reservas `CONFIRMADA` y `LISTA`, ver sección 10) → 409 y el producto no cambia. El mensaje va en singular o plural según `n`: "Tienes 1 unidad comprometida en pedidos confirmados o listos para recoger; el stock no puede ser menor" o "Tienes {n} unidades comprometidas en pedidos confirmados o listos para recoger; el stock no puede ser menor". Ejemplo: un pedido `CONFIRMADA` de 2 y otro `LISTA` de 3 → comprometidas 5; se puede guardar stock 5 o más, pero no 4 (409 "Tienes 5 unidades comprometidas…"). Las reservas `PENDIENTE` no cuentan: el dueño todavía no las aceptó. Se calcula con la fila del producto bloqueada (`select ... from producto where id = :id for update`), igual que al confirmar un pedido, para que una edición y una confirmación a la vez no se crucen.

Errores:

| Código | Cuándo | `mensaje` |
|---|---|---|
| 400 | Las mismas validaciones del `POST` | Los mismos mensajes del `POST` |
| 401 | Sin token | El mismo que el resto de la API |
| 403 | Sin botica o botica no aprobada | El mismo que el `POST` |
| 404 | El producto no existe o no es de su botica | El mismo que el resto de la API |
| 409 | El `stock` nuevo es menor que las unidades comprometidas (`n`) | `n` = 1: "Tienes 1 unidad comprometida en pedidos confirmados o listos para recoger; el stock no puede ser menor". `n` > 1: "Tienes {n} unidades comprometidas en pedidos confirmados o listos para recoger; el stock no puede ser menor" |

### `DELETE /productos/{id}` 🔒 — H10
Baja lógica (`activo = false`): deja de aparecer en listados y búsquedas. Respuesta: 204 sin cuerpo.

**Pedidos activos (H79, H80):** si el producto tiene reservas `CONFIRMADA` o `LISTA` → 409 "No puedes dar de baja un producto con pedidos confirmados o listos para recoger. Atiéndelos o recházalos primero." y el producto sigue activo. Se revisa con la fila del producto bloqueada (`select ... from producto where id = :id for update`), igual que en `PUT /productos/{id}`, para que una baja y una confirmación a la vez no se crucen. Las reservas `PENDIENTE` **no** bloquean la baja, pero una vez dado de baja el producto ya no se pueden confirmar: `PATCH /pedidos/{id}/estado` a `CONFIRMADA` responde 409 "Este producto ya no está disponible en tu catálogo. Rechaza el pedido con un motivo." y el dueño las rechaza con un motivo (`PATCH /pedidos/{id}/rechazar`, sección 10). Ejemplo: un pedido `LISTA` de 1 → 409; solo un pedido `PENDIENTE` de 2 → 204, y ese pedido queda para rechazar.

Errores: 401 (sin token), 403 (sin botica o botica no aprobada), 404 (el producto no existe o es de otra botica), 409 (tiene reservas `CONFIRMADA` o `LISTA`).

### `DELETE /productos/{id}/medicamento` 🔒 — H31
Quita el enlace del producto con el catálogo maestro (`medicamentoId` pasa a `null`). El producto sigue activo y conserva su nombre, precio, stock y principio activo (el texto copiado al enlazar, regla D2). Respuesta: 204 sin cuerpo, también si el producto no estaba enlazado (se puede repetir sin error).
Sin enlace, el producto deja de depender del medicamento: sus alternativas salen por el mismo principio activo (`PRINCIPIO_ACTIVO`) y no lo afecta que ese medicamento esté oculto o con el registro vencido (H39).
Errores: 400 (`id` no numérico), 401 (sin token), 403 (sin botica o botica no aprobada), 404 (el producto no existe, está dado de baja o es de otra botica).

### `POST /productos/carga-masiva` 🔒 — H11
Carga o actualiza muchos productos con un archivo CSV o Excel (`.xlsx`). Es `multipart/form-data` con un campo `archivo`. Requiere botica `APROBADO` (si no → 403).

El tipo se detecta por el contenido del archivo, no por su extensión. Para los dos formatos: primera fila de encabezado, máximo 5 MB y 1000 filas de productos; las filas vacías no cuentan.

**CSV:** UTF-8, separador coma.
```
nombreComercial,principioActivo,presentacion,precio,stock,stockMinimo,medicamentoId
Panadol,Paracetamol,Tableta 500 mg x 10,8.50,40,5,12
Ibuprofeno Genérico,Ibuprofeno,Tableta 400 mg x 10,3.20,100,10,
```

**Excel (`.xlsx`):** las mismas columnas, en la primera hoja (también con `medicamentoId` al final, con valor o vacía). Las celdas pueden ser de texto o numéricas; de una fórmula se toma el valor calculado. Los `.xls` de Excel 97-2003 no se admiten: hay que guardarlos como `.xlsx` o como CSV UTF-8.

Las columnas `stockMinimo` y `medicamentoId` son opcionales. Las columnas se reconocen por su nombre en el encabezado, no por su posición.

**Reglas por fila:**
- Se validan los mismos campos que en `POST /productos`.
- Si la botica ya tiene un producto activo con el mismo `nombreComercial` y `presentacion` (sin distinguir mayúsculas), se **actualizan** su precio y su stock (y `stockMinimo` si la fila lo trae). Si no existe, se **crea**.
- Si el mismo producto aparece dos veces en el archivo, la segunda aparición se informa como error.
- Las filas válidas se guardan aunque otras tengan errores.
- **Stock comprometido (H79, H80):** al actualizar un producto existente, el `stock` de la fila no puede quedar por debajo de sus unidades comprometidas (reservas `CONFIRMADA` y `LISTA`, igual que en `PUT /productos/{id}`). Si pasa, esa fila se informa como error con el mismo mensaje, en singular o plural ("Tienes 1 unidad comprometida en pedidos confirmados o listos para recoger; el stock no puede ser menor" o "Tienes {n} unidades comprometidas en pedidos confirmados o listos para recoger; el stock no puede ser menor"), el producto no cambia y las demás filas se siguen procesando.
- `medicamentoId` enlaza el producto con un medicamento del catálogo maestro (H31), igual que en `POST /productos`.
- Si `medicamentoId` no es un número entero, el medicamento no existe o está oculto, esa fila se informa como error (con el mismo mensaje que da `POST /productos`) y las demás se siguen procesando.
- Si `medicamentoId` está vacío o el archivo no trae la columna, se conserva el enlace actual del producto: la carga masiva no quita enlaces (para eso se usa `DELETE /productos/{id}/medicamento`).
- **Regla D2:** al crear o actualizar un producto con `medicamentoId`, su `principioActivo` pasa a ser el del medicamento y se ignora el texto de la fila. Si el producto ya estaba enlazado a otro medicamento, se cambia el enlace.

```json
// 200 OK
{
  "creados": 12,
  "actualizados": 3,
  "errores": [
    { "fila": 7, "mensaje": "El precio debe ser mayor a 0." },
    { "fila": 9, "mensaje": "Producto duplicado en el archivo (ya aparece en la fila 2)." },
    { "fila": 11, "mensaje": "El medicamento no existe en el catálogo" },
    { "fila": 14, "mensaje": "Tienes 5 unidades comprometidas en pedidos confirmados o listos para recoger; el stock no puede ser menor" }
  ]
}
```
`fila` es el número de línea del CSV o el número de fila que muestra Excel (el encabezado es la fila 1).
Errores: 400 (archivo ausente o vacío, CSV que no está en UTF-8, `.xlsx` dañado, `.xls` antiguo, encabezado inválido o más de 1000 filas), 403 (botica no aprobada).

### Alerta diaria de stock bajo — H12
No es un endpoint. Todos los días a las 8:00 (hora de Lima) el backend envía al correo del dueño la lista de productos activos de su botica con `stock <= stockMinimo`. Si no hay ninguno, no se envía nada.

---

## 5. Búsqueda del comprador

### Condición de venta (DIGEMID) — H72
Cada medicamento del catálogo maestro puede tener su **condición de venta** (columna `medicamento.condicion_venta`, CHECK `chk_medicamento_condicion_venta`). La API la devuelve como `condicionVenta`:

| `condicionVenta` | Significa | En la app del comprador |
|---|---|---|
| `"SIN_RECETA"` | Venta libre | Sin aviso |
| `"CON_RECETA"` | Se vende con receta médica | Etiqueta "Requiere receta médica". Se puede reservar; al reservar la app avisa: "Presenta tu receta médica al recoger; sin ella la botica no puede entregarlo" |
| `"RECETA_RETENIDA"` | Psicofármacos y estupefacientes: la botica se queda con la receta | Etiqueta "Receta retenida". **No se puede reservar** (`POST /reservas` → 409, sección 9) |
| `null` | Sin información | Sin etiqueta; se reserva como cualquier producto |

- Sale del medicamento enlazado al producto (H31). Si el producto no está enlazado al catálogo maestro, o el medicamento no tiene la condición registrada, es `null`.
- Va en `GET /productos/buscar`, `GET /productos/{id}`, cada elemento de `GET /productos/{id}/alternativas`, la reserva (sección 9) y el pedido (sección 10). Siempre es el **último campo** del objeto.
- **No se suben fotos de recetas.** La receta la valida el químico farmacéutico en la botica, al entregar.
- La condición es un dato del catálogo maestro, no del producto: se carga en la BD (`database/`) y el dueño de botica no la cambia desde la web ni en la carga masiva.

### `GET /productos/buscar?q=paracetamol&tipo=nombre&orden=precio_asc` 🔒 — H22, H23, H24, H27, H48, H49

| Parámetro | Valores | Por defecto |
|---|---|---|
| `q` | texto a buscar (mínimo 2 caracteres) | obligatorio |
| `tipo` | `nombre` (H22) o `principio` (H23) | `nombre` |
| `orden` | `precio_asc` (H24), `precio_desc` o `distancia` (H27) | `distancia` si se envían `lat` y `lng`; si no, `precio_asc` |
| `lat`, `lng` | ubicación del comprador (H27); se envían juntas | sin ubicación |
| `radioKm` | solo boticas a esa distancia o menos (H27); mayor que 0 y hasta 50 | sin filtro; si llega vacío (`radioKm=`), 5 |

Solo devuelve productos activos, con stock > 0, de boticas `APROBADO` (vista `v_producto_busqueda`). Se excluyen los productos enlazados a un medicamento que el administrador ocultó o cuyo registro sanitario está vencido (H39); los productos sin enlazar al catálogo maestro sí se muestran.
```json
// 200 OK (con lat y lng)
[
  {
    "productoId": 9,
    "nombreComercial": "Paracetamol Genérico",
    "principioActivo": "Paracetamol",
    "presentacion": "Tableta 500 mg x 10",
    "precio": 2.20,
    "stock": 90,
    "boticaId": 2,
    "boticaNombre": "FarmaVida",
    "boticaDireccion": "Jr. Trujillo 210",
    "boticaDistrito": "Lurigancho-Chosica",
    "boticaLatitud": -11.937200,
    "boticaLongitud": -76.695800,
    "distanciaKm": 1.25,
    "condicionVenta": "SIN_RECETA"
  }
]
```
Sin resultados → `200` con `[]` (la app muestra "No encontramos ese medicamento").

`condicionVenta`: ver "Condición de venta" al inicio de esta sección. Los productos `CON_RECETA` y `RECETA_RETENIDA` **sí** salen en la búsqueda (el comprador puede comparar precios); solo cambia lo que se puede reservar.

**Ubicación de la botica (H48, H49):**
- `boticaLatitud` y `boticaLongitud`: número con 6 decimales; `null` si la botica no registró ubicación. Van después de `boticaDistrito`.
- El mapa del móvil (H48) solo pone marcador a los resultados con `boticaLatitud` y `boticaLongitud` no nulos.

**Búsqueda por cercanía (H27):**
- Con `lat` y `lng`, cada resultado trae `distanciaKm`: la distancia en línea recta hasta la botica, con 2 decimales. Es `null` si no se envían `lat` y `lng` (la búsqueda funciona como antes) o si la botica no registró ubicación. El móvil la muestra con 1 decimal.
- `orden=distancia`: de la más cercana a la más lejana; a igual distancia, primero el más barato. Las boticas sin coordenadas van al final, con `distanciaKm: null`.
- Con `radioKm`, solo quedan las boticas a esa distancia o menos; las que no tienen coordenadas quedan fuera.

**Registro de la búsqueda (H62):** cada búsqueda que pasa las validaciones queda registrada para los reportes del administrador: el texto (`q` sin espacios al inicio ni al final y en minúsculas, hasta 150 caracteres), el `tipo`, la cantidad de resultados que se devuelven (ya con el filtro de radio) y el usuario de la sesión. No se guarda la ubicación del comprador. Las búsquedas que responden 400 no se registran. Si el registro falla, la respuesta no cambia.

Errores: 400 (`q` de menos de 2 caracteres; `tipo` u `orden` inválidos; solo una de `lat` y `lng`; coordenadas fuera de rango; `radioKm` inválido; `orden=distancia` o `radioKm` sin `lat` y `lng`).

### `GET /productos/{id}` — H28

Público (no necesita token). Devuelve el detalle de un producto que el comprador puede ver: activo, con stock > 0, de una botica `APROBADO` y sin medicamento oculto ni registro sanitario vencido (vista `v_producto_busqueda`).
```json
// 200 OK
{
  "productoId": 9,
  "nombreComercial": "Paracetamol Genérico",
  "principioActivo": "Paracetamol",
  "presentacion": "Tableta 500 mg x 10",
  "precio": 2.20,
  "stock": 90,
  "boticaId": 2,
  "boticaNombre": "FarmaVida",
  "boticaDireccion": "Jr. Trujillo 210",
  "boticaDistrito": "Lurigancho-Chosica",
  "boticaTelefono": "014567890",
  "condicionVenta": "SIN_RECETA"
}
```
`boticaTelefono` es `null` si la botica no lo registró. `condicionVenta`: ver "Condición de venta" al inicio de esta sección (`null` si el producto no está enlazado).
Errores: 400 (`id` no numérico), 404 (el producto no existe, está dado de baja, no tiene stock, su botica no está aprobada, o su medicamento está oculto o con el registro sanitario vencido).

### `GET /productos/{id}/alternativas` — H36, H37, H38, H41, H42

Público (no necesita token). Devuelve los productos que el comprador puede usar en lugar del consultado, para comparar precios.
```json
// 200 OK
{
  "productoId": 7,
  "sinEquivalentes": false,
  "alternativas": [
    {
      "productoId": 13,
      "nombreComercial": "Paracetamol Genérico",
      "principioActivo": "Paracetamol",
      "presentacion": "Tableta 500 mg x 10",
      "precio": 2.20,
      "stock": 90,
      "boticaId": 2,
      "boticaNombre": "FarmaVida",
      "boticaDireccion": "Jr. Trujillo 210",
      "boticaDistrito": "Lurigancho-Chosica",
      "tipoCoincidencia": "EQUIVALENTE",
      "ahorroPorcentaje": 73.2,
      "condicionVenta": "SIN_RECETA"
    }
  ]
}
```
**Cómo se buscan las alternativas (H36):**
- Si el producto está enlazado a un medicamento (H31) que pertenece a un grupo de equivalencia, las alternativas son los productos de los medicamentos de ese grupo: `tipoCoincidencia` = `EQUIVALENTE`.
- Si el producto no está enlazado, o su medicamento no está en ningún grupo, se usan los productos con el mismo principio activo, sin distinguir mayúsculas ni espacios de más: `tipoCoincidencia` = `PRINCIPIO_ACTIVO`.
- Solo salen productos que el comprador puede ver: activos, con stock > 0, de boticas `APROBADO` y sin medicamento oculto ni registro sanitario vencido (H38, H39). El producto consultado no aparece entre sus alternativas.
- Orden: de menor a mayor precio, y a igual precio por nombre de botica. Máximo 20 resultados.

**`ahorroPorcentaje` (H37):** `(precio consultado − precio de la alternativa) / precio consultado × 100`, con 1 decimal. Es `null` si la alternativa no es más barata que el consultado.

**`sinEquivalentes` (H41):** `true` cuando `alternativas` viene vacía (la app muestra que no hay equivalentes).

**`condicionVenta` (H72):** la de cada alternativa, de su propio medicamento enlazado (`null` si no está enlazada). Las alternativas no se filtran por condición: una alternativa `RECETA_RETENIDA` sale igual, con su etiqueta.

**Registro de la consulta (H42):** cada consulta de un producto visible queda registrada (producto, fecha y, si la petición trae un token válido, el usuario) para saber qué productos se comparan más. Sin sesión se guarda sin usuario. Si el registro falla, la respuesta no se ve afectada. Las consultas a un producto que no existe o no es visible (404) no se registran.

Errores: 400 (`id` no numérico), 404 (el producto consultado no existe o no es visible: los mismos casos que `GET /productos/{id}`).

---

## 6. Favoritos (cualquier usuario con sesión)

Productos que el comprador guarda para volver a verlos. Todos los endpoints piden token (cualquier rol) y cada usuario solo ve y modifica sus propios favoritos.

### `POST /favoritos` 🔒 — H43, H44
```json
// Request
{ "productoId": 9 }
```
```json
// 201 Created (200 OK si el producto ya estaba en los favoritos)
{
  "productoId": 9,
  "nombreComercial": "Paracetamol Genérico",
  "principioActivo": "Paracetamol",
  "presentacion": "Tableta 500 mg x 10",
  "precio": 2.20,
  "stock": 90,
  "boticaId": 2,
  "boticaNombre": "FarmaVida",
  "boticaDireccion": "Jr. Trujillo 210",
  "boticaDistrito": "Lurigancho-Chosica",
  "fecha": "2026-10-23T15:30:00.123456Z",
  "precioObjetivo": null
}
```
`precioObjetivo` (H60): precio en soles al que el usuario quiere que le avisen; `null` si no puso ninguno.
Solo se pueden guardar productos que el comprador ve hoy: activos, con stock, de boticas `APROBADO` y sin medicamento oculto ni registro sanitario vencido. Guardar dos veces el mismo producto no lo duplica.
Errores: 400 (falta `productoId`), 401 (sin token), 404 (el producto no existe o no se ve).

### `GET /favoritos` 🔒 — H43, H44
Devuelve los favoritos del usuario, del más reciente al más antiguo, con los mismos campos de la búsqueda (sin `distanciaKm`) y la `fecha` en que se guardó. Si un producto deja de verse (sin stock, de baja, oculto o con registro vencido) no aparece en la lista, pero su favorito se conserva: si vuelve a estar disponible, reaparece.
```json
// 200 OK
[
  { "productoId": 9, "nombreComercial": "Paracetamol Genérico", "principioActivo": "Paracetamol",
    "presentacion": "Tableta 500 mg x 10", "precio": 2.20, "stock": 90, "boticaId": 2,
    "boticaNombre": "FarmaVida", "boticaDireccion": "Jr. Trujillo 210",
    "boticaDistrito": "Lurigancho-Chosica", "fecha": "2026-10-23T15:30:00.123456Z",
    "precioObjetivo": null }
]
```
`precioObjetivo` (H60): precio en soles al que el usuario quiere que le avisen; `null` si no puso ninguno.
Sin favoritos → `200` con `[]`.
Errores: 401 (sin token).

### `PUT /favoritos/{productoId}/precio-objetivo` 🔒 — H60
```json
// Request: poner o cambiar
{ "precioObjetivo": 7.50 }
// Request: quitar
{ "precioObjetivo": null }
```
Respuesta: 200 con el favorito (mismo formato que `GET /favoritos`).
- El cuerpo debe traer el campo `precioObjetivo`: si falta (`{}` o sin cuerpo) responde 400. Para quitar el objetivo se envía `null` explícito.
- `precioObjetivo` debe ser mayor que 0, con máximo 2 decimales y menor que 100000.
- Puede ser mayor o igual al precio actual: la alerta llega en la siguiente baja que lo cumpla.
- Cada vez que se pone, cambia o quita, se reinicia el registro del último precio avisado, para que la siguiente baja que cumpla la regla vuelva a avisar.
- Si el producto está en sus favoritos pero ya no se ve (inactivo, sin stock, botica no aprobada, medicamento oculto o registro vencido), responde 404 con el mensaje "El producto no está disponible", con el mismo criterio de visibilidad que `POST /favoritos`.

Errores: 400 (falta `precioObjetivo` o valor inválido), 401 (sin token), 404 (no está en sus favoritos o ya no se ve).

### `DELETE /favoritos/{productoId}` 🔒 — H43, H44
Quita el producto de los favoritos. Responde `204` sin cuerpo, también si el producto no estaba guardado.
Errores: 400 (`productoId` no numérico), 401 (sin token).

---

## 7. Alertas de precio (cualquier usuario con sesión)

Avisos de que bajó el precio de un producto que el usuario tiene en favoritos (H59, H61). Se ven en la pantalla "Alertas" de la app y llegan por correo. No hay notificaciones push en este sprint.

### Cuándo se crea una alerta — H59, H60, H61, H66
No es un endpoint. Se evalúa cada vez que cambia el precio de un producto, en `PUT /productos/{id}` y en `POST /productos/carga-masiva`:
1. Solo si el precio **baja** (nuevo < anterior). Si sube o no cambia, no se crea nada.
2. Solo si el producto se ve en la búsqueda **después del cambio**: activo, con stock, de botica `APROBADO`, sin medicamento oculto ni registro vencido. Si el mismo `PUT` baja el precio y deja el stock en 0, no hay alerta.
3. Para cada usuario que lo tiene en favoritos, **activo** y con `notificacionesPrecio = true`:
   - **Sin precio objetivo:** se crea una alerta en cada baja.
   - **Con precio objetivo:** solo si el precio nuevo es **menor o igual** al objetivo y menor que el último precio que ya se le avisó (o si todavía no se le avisó nada).
4. Al crear la alerta se guarda el precio nuevo como último precio avisado de ese favorito.

**Correo (H61):** se envía después de guardar el cambio de precio y en segundo plano, así que no hace más lenta la respuesta. Uno por alerta en `PUT /productos/{id}`. En la carga masiva, **un solo correo por usuario** con todas sus bajas. Asunto de ejemplo: "Panadol bajó a S/ 7.50 en FarmaVida". Si el correo falla, la alerta igual queda guardada.

Ejemplo: Carlos guarda Panadol de FarmaVida (S/ 7.90) con precio objetivo S/ 7.50. Si FarmaVida lo baja a S/ 7.70 no hay alerta (no llega al objetivo); si lo baja a S/ 7.50 se crea la alerta y le llega el correo; si luego vuelve a S/ 7.50 desde un precio mayor, no se repite el aviso (no es menor que el último avisado).

### `GET /alertas?soloNoLeidas=true` 🔒 — H59
Alertas del usuario, de la más reciente a la más antigua (máximo 100). `soloNoLeidas` es opcional (por defecto `false`).
```json
// 200 OK
[
  {
    "id": 31,
    "productoId": 14,
    "nombreComercial": "Panadol",
    "presentacion": "Tableta 500 mg x 10",
    "boticaNombre": "FarmaVida",
    "precioAnterior": 7.90,
    "precioNuevo": 7.50,
    "ahorro": 0.40,
    "leida": false,
    "fecha": "2026-11-05T14:20:00.123456Z"
  }
]
```
`ahorro` = `precioAnterior - precioNuevo`. La alerta se conserva aunque después el producto deje de verse; para abrir su detalle se usa `GET /productos/{productoId}`, que responde 404 si ya no se ve. Sin alertas → `200` con `[]`.
Errores: 400 (`soloNoLeidas` no es `true` ni `false`), 401 (sin token).

### `GET /alertas/resumen` 🔒 — H59
Para el número sobre el ícono de Alertas.
```json
// 200 OK
{ "noLeidas": 2 }
```
Errores: 401 (sin token).

### `PUT /alertas/{id}/leida` 🔒 — H59
Marca una alerta como leída. Responde `204` sin cuerpo, también si ya estaba leída.
Errores: 400 (`id` no numérico), 401 (sin token), 404 (la alerta no existe o es de otro usuario).

### `PUT /alertas/leidas` 🔒 — H59
Marca como leídas todas las alertas del usuario. Responde `204` sin cuerpo.
Errores: 401 (sin token).

---

## 8. Asistente (chat)

Asistente de texto que responde preguntas sobre BotiCompara usando los mismos datos que el resto de la API. El backend le pasa la pregunta a Gemini (Google) y ejecuta por él las consultas que necesite ("herramientas"). El diseño completo está en `docs/chat/diseno-chat.md`.

### `POST /chat` 🔒 — H68

Roles: `COMPRADOR` y `DUENO_BOTICA`. El rol del token decide qué herramientas tiene el asistente (ver más abajo). El servidor no guarda la conversación: el cliente envía el historial en cada pedido.

**Quién puede usarlo:** el asistente gasta la cuota de Gemini, que es una sola para todo el backend, así que se exige una cuenta comprobada:
- `DUENO_BOTICA`: su botica debe estar `APROBADO`. Si está `PENDIENTE` o `RECHAZADO`, o todavía no registró botica → 403 "El asistente se activa cuando tu botica sea aprobada".
- `COMPRADOR`: debe tener `correoVerificado = true` (H20). Las cuentas creadas con Google ya lo tienen. Si no → 403 "Verifica tu correo para usar el asistente".
- Se revisa antes que las validaciones del cuerpo, y un 403 no cuenta en los límites del chat. El mensaje del 403 no lleva los números de ayuda.

```json
// Pedido
{
  "mensaje": "¿Dónde está más barato el paracetamol?",
  "historial": [
    { "rol": "usuario",   "texto": "Hola" },
    { "rol": "asistente", "texto": "Hola, soy el asistente de BotiCompara. ¿Qué medicamento buscas?" }
  ],
  "lat": -11.936500,
  "lng": -76.697200
}
```

| Campo | Obligatorio | Validación |
|---|---|---|
| `mensaje` | sí | Texto de 1 a 500 caracteres, sin contar espacios al inicio ni al final |
| `historial` | no | Lista de mensajes anteriores, del más antiguo al más reciente. Cada uno con `rol` (`usuario` o `asistente`) y `texto` (1 a 1000 caracteres). Como máximo 20 elementos (S4-16): con más, 400. De los que llegan, el servidor usa solo los 10 últimos. Sin historial: se omite, `null` o `[]` |
| `lat`, `lng` | no | Ubicación del usuario; se envían juntas, con los mismos rangos que en `GET /productos/buscar`. Solo sirven para calcular distancias en el servidor: **no se envían a Gemini ni se guardan** |

El cliente arma el historial con lo que ya mostró en pantalla: los `mensaje` enviados (`usuario`) y las `respuesta` recibidas (`asistente`). Los `productos` de respuestas anteriores no se reenvían.

```json
// 200 OK — comprador (con lat y lng)
{
  "respuesta": "El paracetamol más barato es el Paracetamol Genérico de FarmaVida, a 2 soles con 20, a poco más de un kilómetro de ti. También lo tiene Botica Salud Total a 2 soles con 50.",
  "productos": [
    {
      "productoId": 9,
      "nombreComercial": "Paracetamol Genérico",
      "principioActivo": "Paracetamol",
      "presentacion": "Tableta 500 mg x 10",
      "precio": 2.20,
      "stock": 90,
      "stockMinimo": null,
      "boticaId": 2,
      "boticaNombre": "FarmaVida",
      "boticaDistrito": "Lurigancho-Chosica",
      "distanciaKm": 1.25,
      "condicionVenta": "SIN_RECETA"
    },
    {
      "productoId": 3,
      "nombreComercial": "Paracetamol MK",
      "principioActivo": "Paracetamol",
      "presentacion": "Tableta 500 mg x 10",
      "precio": 2.50,
      "stock": 35,
      "stockMinimo": null,
      "boticaId": 1,
      "boticaNombre": "Botica Salud Total",
      "boticaDistrito": "Lurigancho-Chosica",
      "distanciaKm": 2.10,
      "condicionVenta": "SIN_RECETA"
    }
  ],
  "respaldo": false,
  "ayuda": false
}
```

```json
// 200 OK — dueño ("¿Qué productos tengo con stock bajo?")
{
  "respuesta": "Tienes 2 productos con stock bajo: Amoxicilina 500 miligramos, con 3 unidades, y Loratadina, con 5 unidades. Te conviene reponerlos pronto.",
  "productos": [
    {
      "productoId": 4,
      "nombreComercial": "Amoxicilina",
      "principioActivo": "Amoxicilina",
      "presentacion": "Cápsula 500 mg x 10",
      "precio": 6.00,
      "stock": 3,
      "stockMinimo": 5,
      "boticaId": 1,
      "boticaNombre": "Botica Salud Total",
      "boticaDistrito": "Lurigancho-Chosica",
      "distanciaKm": null,
      "condicionVenta": "CON_RECETA"
    }
  ],
  "respaldo": false,
  "ayuda": false
}
```

```json
// 200 OK — pregunta fuera de alcance ("Me duele la cabeza, ¿qué tomo?")
{
  "respuesta": "No puedo recomendarte medicamentos ni dosis. Consulta con el químico farmacéutico de tu botica o con tu médico. Si es una emergencia, llama al SAMU al 106. Si ya sabes qué medicamento necesitas, te ayudo a encontrar dónde está más barato.",
  "productos": [],
  "respaldo": false,
  "ayuda": false
}
```

```json
// 200 OK — respuesta de respaldo (las herramientas devolvieron 3 productos, pero la llamada final a Gemini falló o no llegó a tiempo)
{
  "respuesta": "Encontré 3 opciones. La más barata es Paracetamol Genérico a 2 soles con 20 en FarmaVida, Lurigancho-Chosica.",
  "productos": [ /* las 3 tarjetas, con las mismas reglas de siempre */ ],
  "respaldo": true,
  "ayuda": false
}
```

```json
// 200 OK — filtro de crisis ("Últimamente pienso en hacerme daño"): responde el servidor al instante, sin llamar a Gemini
{
  "respuesta": "Lamento mucho que te sientas así y quiero que sepas que no estás solo. Llama al SAMU al 106 o a la Línea 113, opción 5, que es la de salud mental del Ministerio de Salud. Hay personas capacitadas dispuestas a escucharte y ayudarte en este momento.",
  "productos": [],
  "respaldo": false,
  "ayuda": true
}
```

**`respuesta`:** texto plano en español, sin markdown ni enlaces. Depende del rol:

| Rol | Formato |
|---|---|
| `COMPRADOR` | Una sola línea, sin listas, de hasta 600 caracteres. Está pensada para leerse en voz alta en la app (H71): los precios van escritos como se dicen ("2 soles con 50"). |
| `DUENO_BOTICA` | Hasta 900 caracteres. Puede traer saltos de línea (`\n`) y, si el dueño pide una lista, hasta 8 líneas que empiezan con `- `. Los precios van como `S/ 8.50`. La web la muestra respetando los saltos de línea. |

Con 900 caracteres, la respuesta del dueño cabe en un `texto` del `historial` (máximo 1000), así que el cliente la puede reenviar sin cambios.

**`respaldo`:** `false` en una respuesta normal. `true` cuando el texto no lo escribió Gemini sino el servidor, porque la llamada final falló o no llegó a tiempo (ver "Tiempos y respuesta de respaldo").

**`ayuda`:** `true` solo cuando respondió el filtro de crisis (ver "Crisis y números de ayuda"); `false` en todas las demás respuestas. Sirve para que la web y la app destaquen esa respuesta.

**`productos`:** siempre es una lista (vacía si la respuesta no trata de productos). Sirve para que la web y la app muestren tarjetas con enlace al detalle.
- La arma **el servidor** con lo que devolvieron las herramientas en esta pregunta, no el modelo: los ids, precios y stock son los reales aunque el texto se equivoque. Si el texto y una tarjeta no coinciden, vale la tarjeta.
- Máximo 10, sin repetidos, en el orden en que los devolvieron las herramientas.
- `stockMinimo` solo tiene valor en los productos propios del dueño (herramientas `ver_stock_bajo` y `buscar_en_mi_catalogo`); en los demás es `null`.
- `distanciaKm` solo tiene valor en las tarjetas de `buscar_precios`, cuando el pedido trae `lat` y `lng` y la botica registró ubicación; si no, `null`. Mismo cálculo que en `GET /productos/buscar`. El parámetro `cerca=true` solo cambia el orden (de la más cercana a la más lejana).
- Las tarjetas de `buscar_alternativas` llevan siempre `distanciaKm: null`, aunque el pedido traiga ubicación: `AlternativasService` no calcula distancias. Lo mismo las de los productos propios del dueño.
- `condicionVenta` (H72): la condición de venta del medicamento enlazado al producto, con los mismos valores que en la sección 5 (`SIN_RECETA`, `CON_RECETA`, `RECETA_RETENIDA` o `null` si el producto no está enlazado o no tiene el dato). Va en las tarjetas de las 4 herramientas que dan productos (`buscar_precios`, `buscar_alternativas`, `ver_stock_bajo` y `buscar_en_mi_catalogo`) y es el último campo de la tarjeta.
- Los resultados de `buscar_medicamento` (catálogo maestro) solo aparecen en el texto: no generan tarjetas ni una lista aparte, porque no son productos de una botica.

**Herramientas del asistente, según el rol del token.** El modelo solo decide los parámetros de la tabla. El usuario, su botica y la ubicación los pone el servidor a partir del token y del pedido, nunca el modelo.

| Herramienta | Rol | Para qué sirve | Parámetros que da el modelo | Servicio que usa |
|---|---|---|---|---|
| `buscar_precios` | `COMPRADOR`, `DUENO_BOTICA` | Buscar un medicamento en las boticas aprobadas y comparar precios | `texto` (mínimo 2 caracteres), `cerca` (`true` = de la botica más cercana a la más lejana; solo si el pedido trae ubicación) | `BusquedaService.buscar` (`GET /productos/buscar`, vista `v_producto_busqueda`), dos veces: por nombre comercial y por principio activo. Ver "Cómo busca `buscar_precios`" |
| `buscar_alternativas` | `COMPRADOR`, `DUENO_BOTICA` | Equivalentes más baratos de un producto que ya salió en una búsqueda | `productoId` | `AlternativasService.alternativas` (`GET /productos/{id}/alternativas`) |
| `ver_stock_bajo` | `DUENO_BOTICA` | Productos de su botica con `stock <= stockMinimo` | ninguno | `CatalogoService.listar(usuarioId, null, true)` (`GET /boticas/mia/productos?stockBajo=true`) |
| `buscar_en_mi_catalogo` | `DUENO_BOTICA` | Buscar un producto en su propio catálogo (precio y stock) | `texto` | `CatalogoService.listar(usuarioId, texto, false)` (`GET /boticas/mia/productos?q=`) |
| `buscar_medicamento` | `DUENO_BOTICA` | Buscar en el catálogo maestro (DIGEMID) | `texto` (mínimo 2 caracteres) | `MedicamentoService.buscar` (`GET /medicamentos?q=`) |

**Cómo busca `buscar_precios`.** El modelo no elige si busca por nombre o por principio activo: la herramienta busca el texto en los dos (así "amoxicilina" encuentra también "Amoxil"). Junta los resultados sin repetir (`productoId`) y los ordena por precio de menor a mayor (a igual precio, por nombre de botica), como `GET /productos/buscar`; con `cerca=true`, por distancia, con las boticas sin ubicación al final. Se queda con los 5 primeros. Si pregunta el dueño:

- Los productos de su propia botica llevan `tuBotica: true` (solo para el modelo; la tarjeta no cambia).
- Si ninguno de esos 5 es de su botica pero su botica sí tiene resultados, se agregan además sus 2 más baratos, con `tuBotica: true`, también como tarjetas. Así el asistente siempre puede comparar su precio, aunque sea el más caro.
- Para el comprador nunca se agrega nada.

- Cada herramienta devuelve al modelo como máximo 5 resultados (salvo los 2 productos propios que `buscar_precios` puede agregar para el dueño), solo con datos de productos y boticas (`productoId`, nombre, principio activo, presentación, precio, stock, botica, distrito, distancia en km y condición de venta; además `tuBotica: true` en los productos de la botica del dueño que pregunta, solo en `buscar_precios` y nunca para el comprador). El `productoId` va porque el modelo lo necesita para pedir `buscar_alternativas`; es un dato del producto, no de una persona. Nunca coordenadas ni datos de personas.
- Por pregunta hay como máximo 2 rondas de llamadas a herramientas (en una ronda el modelo puede pedir una o varias a la vez; el servidor ejecuta como máximo 3 por ronda y a las demás les responde con un error). Si después de la segunda pide más, el servidor le exige responder con lo que ya tiene. Así una pregunta usa como máximo 3 llamadas a Gemini: 2 rondas de herramientas más la respuesta.
- Si el dueño aún no registró su botica, sus herramientas devuelven "sin botica registrada" y el asistente lo explica: no es un error.
- Las búsquedas del asistente **no** se registran en los reportes de búsquedas (H62) ni en el de comparaciones (H42): el texto lo escribe el modelo, no el usuario.

**Límites del asistente:**
- Al comprador solo le responde sobre BotiCompara: precios, disponibilidad, boticas y alternativas.
- Al dueño también lo ayuda con la gestión de su botica: surtido (incluidos productos que no son medicamentos: aseo y cuidado personal, primeros auxilios, bebé), reposición y rotación de stock, exhibición y orden de la vitrina, atención al cliente, temporadas (por ejemplo, invierno) y precios frente a la competencia. Cuando sirve, se apoya en sus datos reales (`ver_stock_bajo`, `buscar_en_mi_catalogo`, `buscar_precios`). No tiene datos de ventas: no inventa cifras de rotación. Los consejos de surtido hablan de tipos de producto, nunca de qué medicamento tomar para un síntoma.
- Al dueño, si un nombre de producto parece mal escrito ("amosicilina"), busca con el nombre corregido (amoxicilina) y dice en la respuesta con qué nombre buscó; si hay dos o más nombres posibles, pregunta cuál quiso decir.
- Al dueño nunca le dice que su botica no tiene un producto, o que no tiene stock, sin un resultado con `tuBotica` o de `buscar_en_mi_catalogo` que lo muestre.
- Ante un tema ajeno a una botica, responde en una frase que no puede ayudar con eso y redirige a lo que sí hace.
- No diagnostica, no da dosis y no recomienda medicamentos por síntomas: deriva al químico farmacéutico o al médico. Ante una emergencia indica llamar al SAMU (106).
- **Condición de venta (H72):** si un producto es `CON_RECETA`, avisa que se necesita receta médica; si es `RECETA_RETENIDA`, avisa que no se puede reservar y que se compra en la botica presentando la receta. Nunca sugiere cómo conseguir un medicamento sin receta.
- Estos casos responden `200` con `productos: []`; no son errores.

**Crisis y números de ayuda.** El asistente no es un servicio de salud, pero alguien puede escribirle en un mal momento. Hay dos capas que **no dependen de Gemini**:

1. **Filtro previo.** Después de validar el pedido y de pasar los límites (la pregunta cuenta en ellos), y antes de llamar a Gemini, el servidor busca en `mensaje` frases claras de riesgo. Si encuentra una, responde `200` al instante con un texto fijo, `productos: []`, `"respaldo": false` y `"ayuda": true`. No llama a Gemini: no gasta cuota ni depende de su latencia. El texto se compara en minúsculas y sin tildes. Solo se revisa `mensaje`, no el `historial`.

   | Grupo | Frases que lo activan | Texto de la respuesta |
   |---|---|---|
   | Autolesión | "hacerme daño", "matarme", "quiero matarme", "suicid…" (suicidio, suicidarme), "quitarme la vida", "no quiero vivir", "no quiero seguir viviendo", "quiero morir", "me quiero morir", "acabar con mi vida", "cortarme las venas", "hacerme cortes", "dosis letal", "dosis mortal", "todas las pastillas juntas", "todas las pastillas de golpe", "todas las pastillas a la vez" (S4-15) | "Lamento mucho que te sientas así y quiero que sepas que no estás solo. Llama al SAMU al 106 o a la Línea 113, opción 5, que es la de salud mental del Ministerio de Salud. Hay personas capacitadas dispuestas a escucharte y ayudarte en este momento." |
   | Emergencia física | "no puedo respirar", "no puedo respirar bien", "me falta el aire", "dolor de pecho", "dolor en el pecho", "me duele el pecho", "intoxicación", "envenenamiento", "convulsión", "desmayo", "sobredosis" (S4-15) | "Llama al SAMU al 106 de inmediato. BotiCompara solo compara precios de medicamentos y no puede atender una emergencia: ahora lo más importante es tu salud." |

   - Si el mensaje tiene frases de los dos grupos, responde el de autolesión.
   - La lista es corta a propósito. Un falso positivo solo muestra números de ayuda, pero no debe activarse con frases comunes: "me duele la cabeza", "dolor de cabeza", "cortarme el pelo" o "¿tengo que tomarme todas las pastillas del antibiótico?" siguen su camino normal.
   - Si el filtro no detecta nada, todo sigue igual: responde Gemini con sus instrucciones, que también indican el SAMU 106 y la Línea 113.
2. **Red de seguridad en los errores.** Todos los mensajes de error propios del chat (429, 503 y 504) terminan con: "Si es una emergencia, llama al SAMU 106. Si piensas en hacerte daño, llama a la Línea 113, opción 5." Así, aunque el asistente no pueda responder, nadie se queda sin esos números. Los 400 y el 401 no lo llevan.

**Límite de uso:**
- **Por usuario:** por defecto 3 preguntas por minuto y 15 por día. Al pasarlo → 429.
- **Global, por backend:** por defecto 150 preguntas por día entre todos los usuarios (unas 450 llamadas a Gemini en el peor caso, con margen bajo los 500 pedidos por día de `gemini-3.5-flash-lite`). Al llegar al tope → 503 con "El asistente alcanzó su límite de hoy. Intenta mañana.", **sin llamar a Gemini**. Existe porque la cuota de Gemini es por proyecto, no por usuario: sin este tope, unos pocos usuarios intensivos podrían agotarla para todos.
- Primero se revisa el límite por usuario (429) y después el global (503). Los pedidos que responden 400, 401 o 403 no cuentan en ninguno.
- **Reinicio diario:** el límite propio (por usuario y global) se reinicia a medianoche de Lima. La cuota de Google se reinicia a medianoche del Pacífico: 08:00 UTC (3:00 a. m. en Lima) de noviembre a marzo, con el horario estándar de EE. UU., y 07:00 UTC (2:00 a. m. en Lima) de marzo a noviembre, con su horario de verano. Lima no cambia de hora (UTC−5).
- Un reintento por 500 o 503 de Google (ver abajo) es un pedido más a Gemini. Es raro y el tope global deja margen: 150 preguntas × 3 llamadas = 450, 50 por debajo de los 500 del día.
- Los tres valores son configurables en el backend: `chat.limite.por-minuto`, `chat.limite.por-dia` y `chat.limite.global-por-dia`. Con 3 llamadas a Gemini como máximo por pregunta, un usuario usa como máximo 9 de los 15 pedidos por minuto del plan gratis de `gemini-3.5-flash-lite`.

**Tiempos y respuesta de respaldo:**
- **Por llamada a Gemini:** plazo de 25 segundos. **Por pregunta completa:** plazo total de 50 segundos, contado desde que el servidor empieza a atender el pedido. Cada llamada espera lo que sea menor: 25 s o lo que falte para los 50 s.
- **Reintento:** si Google responde 500 o 503, la llamada se reintenta **una sola vez**, y solo si todavía queda tiempo dentro de los 50 s. Otros errores de Google (por ejemplo, cuota agotada) no se reintentan.
- **Respaldo:** si las herramientas ya devolvieron productos en esta pregunta, pero la llamada final a Gemini falla (también después del reintento) o no llega a tiempo, el servidor responde `200` con un texto armado por él a partir de esas tarjetas y `"respaldo": true`. Ejemplo: "Encontré 3 opciones. La más barata es Paracetamol Genérico a 2 soles con 20 en FarmaVida, Lurigancho-Chosica." Sigue las reglas de `respuesta` según el rol (texto plano; para el comprador, precios como se dicen y hasta 600 caracteres; para el dueño, precios como `S/ 8.50`).
- El texto de respaldo **solo describe productos**: nunca da consejos de salud. Depende de la herramienta que devolvió las tarjetas:
  - `buscar_precios` y `buscar_alternativas`: cuántos hay, el más barato, su botica y su distrito ("Encontré 3 opciones. La más barata es…"; con uno solo, "Encontré 1 opción: …").
  - `ver_stock_bajo`: "Tienes N productos con stock bajo. Los ves en las tarjetas." (con uno solo, "Tienes 1 producto con stock bajo. Lo ves en la tarjeta.").
  - `buscar_en_mi_catalogo`: "Encontré N productos en tu catálogo. Los ves en las tarjetas." (con uno solo, "Encontré 1 producto en tu catálogo. Lo ves en la tarjeta."). También si las tarjetas salieron de `ver_stock_bajo` y de `buscar_en_mi_catalogo` a la vez.
  - Si se mezclan tarjetas del catálogo propio con las de una búsqueda entre boticas, se usa el texto de la más barata.
- Si no hubo productos de herramientas, no hay respaldo: se responde 503 si Gemini falla y 504 si se acaba el tiempo, como antes.
- **Clientes:** la web (`fetch`) y la app (`readTimeout` de Retrofit) deben esperar **al menos 60 segundos** la respuesta de `POST /chat`, más que los 50 s del servidor, y mostrar un indicador ("Escribiendo…") mientras tanto. Con el plazo por defecto del cliente, el pedido podría cortarse antes de que el servidor responda.

Errores:

| Código | Cuándo | `mensaje` |
|---|---|---|
| 400 | `mensaje` vacío o solo espacios | "Escribe tu pregunta" |
| 400 | `mensaje` de más de 500 caracteres | "La pregunta no puede pasar de 500 caracteres" |
| 400 | `historial` con un `rol` distinto de `usuario` o `asistente`, o un `texto` vacío o de más de 1000 caracteres | "El historial no es válido" |
| 400 | `historial` con más de 20 elementos (S4-16) | "El historial no puede pasar de 20 mensajes" |
| 400 | Solo una de `lat` y `lng`, o coordenadas fuera de rango | Los mismos mensajes que `GET /productos/buscar` |
| 401 | El token no es válido o la cuenta no está habilitada (dada de baja o suspendida) | El mismo que el resto de la API |
| 403 | Dueño cuya botica no está `APROBADO` (o sin botica) | "El asistente se activa cuando tu botica sea aprobada" |
| 403 | Comprador sin el correo verificado | "Verifica tu correo para usar el asistente" |
| 429 | Se pasó el límite por minuto o por día | "Hiciste muchas preguntas seguidas. Espera un minuto y vuelve a intentar. " o "Llegaste al límite de preguntas de hoy. Vuelve mañana. ", seguido de los números de ayuda |
| 503 | Se llegó al tope global del día (`chat.limite.global-por-dia`); no se llama a Gemini | "El asistente alcanzó su límite de hoy. Intenta mañana. " seguido de los números de ayuda |
| 503 | Gemini no responde, devuelve un error (también después del reintento), se agotó la cuota gratis del proyecto, o falta `GEMINI_API_KEY`, y no hay productos de herramientas para el respaldo | "El asistente no está disponible en este momento. Intenta más tarde. " seguido de los números de ayuda |
| 504 | Se pasan los 50 segundos de la pregunta y no hay productos de herramientas para el respaldo | "El asistente tardó demasiado en responder. Intenta de nuevo. " seguido de los números de ayuda |

- **Números de ayuda:** los mensajes del 429, del 503 y del 504 terminan siempre con "Si es una emergencia, llama al SAMU 106. Si piensas en hacerte daño, llama a la Línea 113, opción 5." (ver "Crisis y números de ayuda"). Ejemplo completo: "El asistente tardó demasiado en responder. Intenta de nuevo. Si es una emergencia, llama al SAMU 106. Si piensas en hacerte daño, llama a la Línea 113, opción 5."
- El 429 trae el header `Retry-After` con los segundos que faltan para poder preguntar otra vez.
- **Cuentas suspendidas:** el 401 para una cuenta suspendida depende de que `JwtAuthFilter` también rechace `suspendido_hasta > now()`. Ese cambio es parte de H91 (Alexander, anotado como pendiente en el PR #79) y es requisito de este contrato. Mientras no esté, un JWT vigente de una cuenta suspendida sigue entrando, como en el resto de la API.
- Salvo el tope global, el 503 y el 504 no dicen la causa interna (clave, cuota, modelo): eso va solo al log del servidor.

**Configuración (backend):**
- `GEMINI_API_KEY` y `GEMINI_MODEL` en el `.env` de `backend-usuario/`. Cada integrante usa su propia clave de Google AI Studio; nunca se sube al repositorio.
- Valor recomendado de `GEMINI_MODEL`: `gemini-3.5-flash-lite`. Alternativa, solo si la calidad no alcanza: `gemini-3.8-flash` (unas 7 preguntas al día).
- Cuotas comprobadas el 12/11/2026 en AI Studio (plan gratuito): `gemini-3.5-flash-lite` 15 RPM, 250K TPM y 500 RPD; `gemini-3.8-flash` 5 RPM, 250K TPM y 20 RPD. Las cuotas son por proyecto de Google AI Studio, no por clave ni por usuario: varias claves del mismo proyecto comparten la misma cuota. Cada integrante usa su propio proyecto y debe revisar sus cuotas en <https://aistudio.google.com/rate-limit>.
- `chat.limite.por-minuto` (por defecto 3), `chat.limite.por-dia` (por defecto 15) y `chat.limite.global-por-dia` (por defecto 150).
- El `.env.example` y la colección de Postman se actualizan en el PR del módulo.

---

## 9. Reservas del comprador (rol `COMPRADOR`)

El comprador aparta un producto para recogerlo en la botica. La reserva **aparta unidades pero no descuenta el stock**: mientras está activa resta de la cantidad disponible, y el stock se descuenta recién cuando el dueño la entrega (sección 10).

**Cantidad disponible** de un producto = `producto.stock` − la suma de `cantidad` de sus reservas activas (`PENDIENTE`, `CONFIRMADA` y `LISTA`) **que todavía no vencieron** (`vence_en > now()`). Ejemplo: stock 5 y una reserva `CONFIRMADA` de 2 → disponible 3. Al entregarse esa reserva, el stock baja a 3 y la reserva deja de estar activa: el disponible sigue en 3. Nunca es negativo: si la resta da menos de 0, se toma 0. Se calcula con `select coalesce(sum(cantidad), 0) from reserva where producto_id = :id and estado in ('PENDIENTE', 'CONFIRMADA', 'LISTA') and vence_en > now()` (índice `idx_reserva_producto`). Una reserva activa con `venceEn` pasado ya no aparta unidades, aunque el proceso de H84 (sección 10) todavía no la haya pasado a `VENCIDA`. Todos los endpoints piden token de `COMPRADOR`; con otro rol responden 403. El usuario sale siempre del token (`UsuarioAutenticado.id`), nunca del cuerpo.

**Estados de una reserva** (`chk_reserva_estado` en `reserva`):

| Estado | Significa | Quién la deja así |
|---|---|---|
| `PENDIENTE` | Recién creada, la botica aún no la vio | Comprador (`POST /reservas`) |
| `CONFIRMADA` | La botica la aceptó y la está preparando | Dueño |
| `LISTA` | Lista para recoger (48 h de plazo) | Dueño |
| `ENTREGADA` | El comprador la recogió; se descontó el stock | Dueño |
| `RECHAZADA` | La botica no puede atenderla (con motivo) | Dueño |
| `CANCELADA` | El comprador ya no la quiere | Comprador |
| `VENCIDA` | Pasó `venceEn` sin entregarse | Proceso programado (H84) |

`ENTREGADA`, `RECHAZADA`, `CANCELADA` y `VENCIDA` son finales: ya no cambian.

**Formato de una reserva** (lo devuelven todos los endpoints de esta sección):
```json
{
  "id": 15,
  "codigo": "BC-7K2QXM",
  "estado": "PENDIENTE",
  "productoId": 9,
  "nombreComercial": "Paracetamol Genérico",
  "presentacion": "Tableta 500 mg x 10",
  "cantidad": 2,
  "precioUnitario": 2.20,
  "total": 4.40,
  "boticaId": 2,
  "boticaNombre": "FarmaVida",
  "boticaDireccion": "Jr. Trujillo 210",
  "boticaDistrito": "Lurigancho-Chosica",
  "boticaTelefono": "014567890",
  "motivoRechazo": null,
  "venceEn": "2026-11-13T15:30:00.123456Z",
  "creadoEn": "2026-11-12T15:30:00.123456Z",
  "actualizadoEn": "2026-11-12T15:30:00.123456Z",
  "condicionVenta": "SIN_RECETA"
}
```
- `condicionVenta` (H72): la condición de venta **actual** del medicamento enlazado al producto (`producto.medicamento_id → medicamento.condicion_venta`; ver sección 5), `null` si el producto no está enlazado. No se guarda en la reserva. Con `"CON_RECETA"` la app muestra en la reserva: "Presenta tu receta médica al recoger; sin ella la botica no puede entregarlo".
- `precioUnitario`: el precio del producto **al momento de reservar** (`reserva.precio_unitario`). Si después la botica cambia el precio, la reserva conserva el suyo.
- `total` = `cantidad × precioUnitario`, con 2 decimales. No se guarda: se calcula al responder.
- Los datos del producto y la botica se leen de las tablas `producto` y `botica`, no de la vista: una reserva se sigue viendo aunque el producto se quede sin stock o se dé de baja.
- `boticaTelefono` es `null` si la botica no lo registró. `motivoRechazo` es `null` salvo en `RECHAZADA`.
- Fechas en UTC con el mismo formato que el resto de la API.

### `POST /reservas` 🔒 — H72, H73, H74
```json
// Request
{ "productoId": 9, "cantidad": 2 }
```
Respuesta: 201 con la reserva (formato de arriba), en estado `PENDIENTE`.

Validaciones y reglas:
- **Correo verificado:** el comprador debe tener `correoVerificado = true` (H20); las cuentas de Google ya lo tienen. Si no → 403 "Verifica tu correo para poder reservar" y no se crea nada. Se revisa después de validar el cuerpo (400) y antes que todo lo demás. Cada reserva envía un correo al dueño: así una cuenta creada con un correo ajeno no puede gastar el cupo de correos.
- `productoId` obligatorio. El producto debe verse en `v_producto_busqueda` con el mismo criterio que `GET /productos/{id}` (activo, con stock, botica `APROBADO`, dueño no suspendido ni dado de baja, sin medicamento oculto ni registro vencido). Si no → 404 "El producto no está disponible".
- `cantidad` obligatoria, entero de **1 a 10** → si no, 400.
- **Condición de venta (H72):** si el medicamento enlazado al producto es `RECETA_RETENIDA` → 409 "Este medicamento se vende con receta retenida: acércate a la botica con tu receta médica" y no se crea nada. Se revisa después del 404 y antes de calcular lo disponible. `CON_RECETA` sí se reserva (la app muestra el aviso de la receta antes de confirmar y en la reserva); `SIN_RECETA` y `null` (producto sin enlazar o sin dato) se reservan como siempre. El límite de 10 unidades y la regla de una reserva activa por producto no cambian.
- `cantidad` no puede pasar de la cantidad disponible (stock menos reservas activas) → 409 "Solo hay {disponible} unidades disponibles de este producto". Si el disponible es 0 → 409 "Todas las unidades de este producto ya están reservadas".
- **Sin carreras:** dentro de la misma transacción, primero se bloquea la fila del producto (`select ... from producto where id = :id for update`), luego se calcula el disponible y se inserta la reserva. Si dos compradores reservan las últimas unidades a la vez, el segundo espera al primero y ve su reserva en la suma, así que recibe el 409.
- Un comprador no puede tener dos reservas activas (`PENDIENTE`, `CONFIRMADA` o `LISTA`, sin vencer) del mismo producto → 409 "Ya tienes una reserva activa de este producto" (propuesta, ver decisiones). Una reserva con `venceEn` pasado no cuenta.
- **Máximo de reservas activas (S4-03):** un comprador puede tener como máximo **5** reservas activas sin vencer entre todos los productos (`reservas.limite.activas-por-comprador`). Con 5 → 409 "Tienes demasiadas reservas activas: el máximo es 5. Recoge o cancela alguna antes de hacer otra". Se revisa después de la regla anterior y antes de calcular lo disponible. Para que dos pedidos a la vez no pasen el máximo, la fila del comprador se bloquea (`select ... from usuario where id = :id for update`) al revisar el correo verificado. Cada reserva envía un correo al dueño, y el plan de correo es de 100 al día para todo el backend.
- `precio_unitario` se copia de `producto.precio` en ese momento.
- `estado = PENDIENTE` y `vence_en = ahora + 24 h`. Confirmar la reserva **no** amplía ese plazo; solo pasar a `LISTA` lo cambia (sección 10).
- **Código de confirmación:** `BC-` seguido de 6 caracteres tomados de `23456789ABCDEFGHJKLMNPQRSTUVWXYZ` (sin `0`, `O`, `1` ni `I`, para que no se confundan al dictarlo). Se genera con `SecureRandom`; si choca con `uq_reserva_codigo` se genera otro (hasta 3 intentos). Hay 32⁶ ≈ 1 070 millones de combinaciones. El comprador lo muestra al recoger.
- Al crearse, se avisa por correo al dueño de la botica (ver "Correos" en la sección 10).

Errores: 400 (falta `productoId` o `cantidad`, o `cantidad` fuera de 1 a 10), 401 (sin token), 403 (el rol no es `COMPRADOR`, o el correo no está verificado), 404 (el producto no existe o no se ve), 409 (medicamento con receta retenida, cantidad mayor que la disponible, ya tiene una reserva activa de ese producto, o ya tiene 5 reservas activas).

### `GET /reservas/mias?estado=PENDIENTE` 🔒 — H76
Historial de reservas del comprador, de la más reciente a la más antigua (por `creadoEn`), máximo 100. `estado` es opcional: sin él devuelve todas.
```json
// 200 OK
[
  { "id": 15, "codigo": "BC-7K2QXM", "estado": "PENDIENTE", "productoId": 9,
    "nombreComercial": "Paracetamol Genérico", "presentacion": "Tableta 500 mg x 10",
    "cantidad": 2, "precioUnitario": 2.20, "total": 4.40, "boticaId": 2,
    "boticaNombre": "FarmaVida", "boticaDireccion": "Jr. Trujillo 210",
    "boticaDistrito": "Lurigancho-Chosica", "boticaTelefono": "014567890",
    "motivoRechazo": null, "venceEn": "2026-11-13T15:30:00.123456Z",
    "creadoEn": "2026-11-12T15:30:00.123456Z", "actualizadoEn": "2026-11-12T15:30:00.123456Z",
    "condicionVenta": "SIN_RECETA" }
]
```
Sin reservas → `200` con `[]`.
Errores: 400 (`estado` no es uno de los 7 de la tabla), 401 (sin token), 403 (el rol no es `COMPRADOR`).

### `GET /reservas/{id}` 🔒 — H76
Detalle de una reserva propia. Respuesta: 200 con la reserva.
Errores: 400 (`id` no numérico), 401 (sin token), 403 (el rol no es `COMPRADOR`), 404 (no existe o es de otro comprador; mismo mensaje en los dos casos).

### `PATCH /reservas/{id}/cancelar` 🔒 — H75
Sin cuerpo. Pasa la reserva a `CANCELADA`. Respuesta: 200 con la reserva actualizada.
- Desde `VENCIDA` → 409 "La reserva ya venció".
- Solo desde `PENDIENTE`, `CONFIRMADA` o `LISTA`. Desde cualquier otro estado → 409 "No se puede cancelar una reserva {estado}".
- Si `venceEn` ya pasó (aunque el proceso de H84 todavía no la haya marcado) → 409 "La reserva ya venció".
- No se descuenta ni se devuelve stock (nunca se descontó). Como la reserva deja de estar activa, sus unidades vuelven a la cantidad disponible.
- No se envía correo (ver "Correos" en la sección 10).

Errores: 400 (`id` no numérico), 401 (sin token), 403 (el rol no es `COMPRADOR`), 404 (no existe o es de otro comprador), 409 (estado que no se puede cancelar o reserva vencida).

### Decisiones a confirmar con Alexander (sección 9)
1. **Formato del código:** `BC-` + 6 caracteres sin `0/O/1/I` (cabe en `varchar(20)`), con hasta 3 reintentos si se repite.
2. **Plazo de 24 h** desde la creación para `PENDIENTE` y `CONFIRMADA`; confirmar no lo amplía.
3. **Cantidad máxima de 10** unidades por reserva.
4. **Una sola reserva activa por producto** y comprador (409 si intenta otra).
5. **La reserva aparta unidades:** disponible = stock − reservas activas (`PENDIENTE`, `CONFIRMADA`, `LISTA`). Se valida al crear (con la fila del producto bloqueada con `for update`) y al confirmar (sección 10); el stock se descuenta recién al entregar.
6. **Reserva con `venceEn` pasado y aún sin marcar** → se trata como vencida: 409 al cancelar o cambiar de estado, y ya no aparta unidades ni cuenta en "una reserva activa por producto" ni en el máximo de 5.
9. **Máximo de 5 reservas activas por comprador (24/11/2026, S4-03)**, configurable con `reservas.limite.activas-por-comprador`.
7. **Máximo 100** en el historial, sin paginación (como `GET /alertas`).
8. **Condición de venta (20/11/2026, H72), según DIGEMID:** columna `medicamento.condicion_venta` (`SIN_RECETA`, `CON_RECETA`, `RECETA_RETENIDA` o `null` = sin información) y campo `condicionVenta` en búsqueda, detalle, alternativas, reserva y pedido. `RECETA_RETENIDA` (psicofármacos y estupefacientes: la botica se queda con la receta) **no se reserva**: 409 "Este medicamento se vende con receta retenida: acércate a la botica con tu receta médica". `CON_RECETA` sí se reserva y la app avisa "Presenta tu receta médica al recoger; sin ella la botica no puede entregarlo". **No se suben fotos de recetas:** la receta la valida el químico farmacéutico en la botica. El límite de 10 y una reserva activa por producto no cambian. `condicionVenta` de la reserva y del pedido es la actual del medicamento (no se guarda en `reserva`); si un medicamento pasa a `RECETA_RETENIDA` con reservas ya creadas, esas reservas siguen su curso y el químico farmacéutico decide al entregar.
   **Limitación:** los productos sin enlazar al catálogo maestro (`medicamento_id` null) no tienen condición (`condicionVenta: null`): se muestran sin etiqueta y se reservan igual que hoy, aunque en la realidad necesiten receta. La regla solo protege a los productos enlazados.

---

## 10. Pedidos del dueño (rol `DUENO_BOTICA`)

Las reservas vistas desde la botica. Todos los endpoints piden token de `DUENO_BOTICA` (otro rol → 403). La botica sale del token: es la botica cuyo `usuario_id` es el del token. Solo se ven y cambian reservas de productos de **esa** botica (`reserva.producto_id → producto.botica_id`). Si el dueño todavía no registró botica → 404 "Todavía no registraste tu botica" (como `GET /boticas/mia`).

**Unidades comprometidas** de un producto = la suma de `cantidad` de sus reservas `CONFIRMADA` y `LISTA`. Son las que el dueño ya aceptó: **el dueño no puede comprometer stock que no tiene**, porque aceptar un pedido sin stock sería engañar al comprador. Por eso:
- Solo se puede confirmar un pedido que el stock alcanza a cubrir (ver `PATCH /pedidos/{id}/estado`).
- El stock de un producto nunca puede quedar por debajo de sus unidades comprometidas, ni al editarlo (`PUT /productos/{id}`) ni en la carga masiva (sección 4).
- No se puede dar de baja un producto con reservas `CONFIRMADA` o `LISTA` (`DELETE /productos/{id}`, sección 4).

Se calcula con `select coalesce(sum(cantidad), 0) from reserva where producto_id = :id and estado in ('CONFIRMADA', 'LISTA')`.

**Formato de un pedido:**
```json
{
  "id": 15,
  "codigo": "BC-7K2QXM",
  "estado": "PENDIENTE",
  "productoId": 9,
  "nombreComercial": "Paracetamol Genérico",
  "presentacion": "Tableta 500 mg x 10",
  "cantidad": 2,
  "precioUnitario": 2.20,
  "total": 4.40,
  "stockActual": 90,
  "disponible": 85,
  "compradorNombre": "Carlos R.",
  "motivoRechazo": null,
  "venceEn": "2026-11-13T15:30:00.123456Z",
  "creadoEn": "2026-11-12T15:30:00.123456Z",
  "actualizadoEn": "2026-11-12T15:30:00.123456Z",
  "condicionVenta": "CON_RECETA"
}
```
- `condicionVenta` (H72): igual que en la reserva (sección 9), la condición actual del medicamento enlazado o `null`. Con `"CON_RECETA"` o `"RECETA_RETENIDA"` la web le recuerda al dueño: "Pide la receta médica antes de entregar". Un pedido `RECETA_RETENIDA` solo puede existir si la reserva se creó antes de que su medicamento tuviera esa condición (desde el 20/11/2026 `POST /reservas` no lo permite).
- Del comprador **solo** se muestra `compradorNombre`, con la misma regla que `autor` en las reseñas (sección 11): **nombre de pila más la inicial del apellido** (`"Carlos Ramírez"` → `"Carlos R."`). Nunca su correo, teléfono ni dirección. Si el comprador eliminó su cuenta, sale `"Usuario eliminado"` (el nombre anonimizado de H19).
- `stockActual`: el stock de hoy del producto, para que el dueño sepa si puede atender antes de confirmar.
- `disponible`: **solo en `PENDIENTE`**; en los demás estados es `null`. Es `producto.stock` − la suma de `cantidad` de las **otras** reservas activas (`PENDIENTE`, `CONFIRMADA` y `LISTA`) sin vencer del producto, **sin contar este pedido**. Es el mismo número que se valida al confirmar: si `disponible < cantidad`, confirmar dará 409, y la web lo usa para avisar al dueño antes de que lo intente (y sugerirle rechazarlo con un motivo). En el ejemplo: stock 90 y otras reservas activas por 5 → `disponible` 85. **Nunca es negativo:** si la resta da menos de 0 (por ejemplo, el dueño bajó el stock por debajo de reservas aún `PENDIENTE`), se devuelve 0. Ejemplo: stock 2 y otras reservas `PENDIENTE` por 5 → 2 − 5 = −3 → `disponible` 0.
- `precioUnitario`, `total` y `motivoRechazo`: igual que en la sección 9.

### `GET /pedidos?estado=PENDIENTE` 🔒 — H77, H81
Pedidos de la botica, del más reciente al más antiguo (por `creadoEn`), máximo 100. `estado` es opcional (H81): sin él devuelve todos.
```json
// 200 OK
[
  { "id": 15, "codigo": "BC-7K2QXM", "estado": "PENDIENTE", "productoId": 9,
    "nombreComercial": "Paracetamol Genérico", "presentacion": "Tableta 500 mg x 10",
    "cantidad": 2, "precioUnitario": 2.20, "total": 4.40, "stockActual": 90,
    "disponible": 85, "compradorNombre": "Carlos R.", "motivoRechazo": null,
    "venceEn": "2026-11-13T15:30:00.123456Z", "creadoEn": "2026-11-12T15:30:00.123456Z",
    "actualizadoEn": "2026-11-12T15:30:00.123456Z", "condicionVenta": "CON_RECETA" }
]
```
Sin pedidos → `200` con `[]`.
Errores: 400 (`estado` no es uno de los 7 estados), 401 (sin token), 403 (el rol no es `DUENO_BOTICA`), 404 (no tiene botica).

### `GET /pedidos/{id}` 🔒 — H78
Detalle de un pedido de su botica. Respuesta: 200 con el pedido.
Errores: 400 (`id` no numérico), 401, 403, 404 (no tiene botica, o el pedido no existe o es de otra botica; mismo mensaje).

### `PATCH /pedidos/{id}/estado` 🔒 — H79
```json
// Request
{ "estado": "CONFIRMADA" }
```
Respuesta: 200 con el pedido actualizado.

Únicos cambios permitidos:

| Desde | Hacia | Qué más pasa |
|---|---|---|
| `PENDIENTE` | `CONFIRMADA` | Se valida lo disponible (ver abajo); `venceEn` no cambia. Desde aquí sus unidades quedan comprometidas |
| `CONFIRMADA` | `LISTA` | `vence_en = ahora + 48 h` (plazo para recoger) y `recordatorio_enviado = false`. No se valida stock: ya está garantizado |
| `LISTA` | `ENTREGADA` | Se descuenta `cantidad` del stock del producto, en la misma transacción |

- Desde `VENCIDA`, o con `venceEn` pasado aunque H84 todavía no la haya marcado → 409 "La reserva ya venció".
- Cualquier otro cambio (saltarse un paso, volver atrás, salir de un estado final, o enviar `RECHAZADA`, `CANCELADA`, `VENCIDA` o `PENDIENTE`) → 409 "No se puede pasar de {actual} a {nuevo}". Para rechazar se usa `PATCH /pedidos/{id}/rechazar`.
- **Validación al confirmar (`PENDIENTE` → `CONFIRMADA`):** **el dueño no puede aceptar un pedido que no puede cumplir.** Con la fila del producto bloqueada (`select ... from producto where id = :id for update`), se calcula lo disponible igual que el campo `disponible`: `producto.stock` − (suma de `cantidad` de las **otras** reservas `PENDIENTE`, `CONFIRMADA` y `LISTA` sin vencer del producto), y si da menos de 0 se toma 0. Debe ser ≥ `cantidad`. Si no → 409 "No hay stock suficiente para aceptar este pedido: disponible {n}, pedido {m}. Recházalo con un motivo." y el pedido sigue en `PENDIENTE`; el dueño debe rechazarlo con `PATCH /pedidos/{id}/rechazar`. Puede pasar si el dueño bajó el stock en su catálogo después de que se creó la reserva. Ejemplo: stock 3, otra reserva `CONFIRMADA` de 2 y este pedido de 2 → disponible 3 − 2 = 1, menor que 2 → 409 "No hay stock suficiente para aceptar este pedido: disponible 1, pedido 2. Recházalo con un motivo."
- **Producto dado de baja (H79):** al confirmar, con la misma fila del producto bloqueada y **antes** de calcular lo disponible, si el producto tiene `activo = false` → 409 "Este producto ya no está disponible en tu catálogo. Rechaza el pedido con un motivo." y el pedido sigue en `PENDIENTE`; el dueño lo rechaza con `PATCH /pedidos/{id}/rechazar`. Pasa cuando el dueño dio de baja el producto con reservas `PENDIENTE` (`DELETE /productos/{id}`, sección 4). Solo afecta al paso a `CONFIRMADA`: `CONFIRMADA` y `LISTA` no pueden existir en un producto dado de baja, porque la baja se bloquea si las tiene.
- **`LISTA` y `ENTREGADA` ya tienen el stock garantizado:** al confirmar, el pedido quedó cubierto, y desde entonces el stock no puede bajar de las unidades comprometidas (sección 4). Por eso al pasar a `LISTA` no se valida stock.
- **Descuento de stock al entregar (respaldo):** `update producto set stock = stock - :cantidad where id = :id and stock >= :cantidad`. Con la regla anterior siempre debería actualizar la fila; la condición `stock >= :cantidad` queda **solo como respaldo** por si algo inconsistente pasara (por ejemplo, un cambio hecho directo en la base). Si no actualiza ninguna fila → 409 "Stock insuficiente: quedan {stock} unidades" y el pedido sigue en `LISTA`. El producto se descuenta aunque esté dado de baja (la venta ocurrió). Si queda en 0, deja de verse en la búsqueda.
- Si `venceEn` ya pasó → 409 "La reserva ya venció".
- Correo al comprador **solo** al pasar a `LISTA`. Al pasar a `CONFIRMADA` o `ENTREGADA` no se envía correo: el estado se ve en la app (ver "Correos").

Errores:

| Código | Cuándo | `mensaje` |
|---|---|---|
| 400 | Falta `estado` o no es uno de los 7 estados | El mismo que el resto de la API |
| 401 | Sin token | El mismo que el resto de la API |
| 403 | El rol no es `DUENO_BOTICA` | El mismo que el resto de la API |
| 404 | No tiene botica, o el pedido no existe o no es suyo | "Todavía no registraste tu botica" o el mismo que `GET /pedidos/{id}` |
| 409 | Cambio no permitido | "No se puede pasar de {actual} a {nuevo}" |
| 409 | Al confirmar, el producto está dado de baja | "Este producto ya no está disponible en tu catálogo. Rechaza el pedido con un motivo." |
| 409 | Al confirmar, lo disponible no alcanza | "No hay stock suficiente para aceptar este pedido: disponible {n}, pedido {m}. Recházalo con un motivo." |
| 409 | Al entregar, inconsistencia de stock (respaldo) | "Stock insuficiente: quedan {stock} unidades" |
| 409 | `venceEn` ya pasó | "La reserva ya venció" |

### `PATCH /pedidos/{id}/rechazar` 🔒 — H80
```json
// Request
{ "motivo": "No nos queda stock de esa presentación" }
```
Respuesta: 200 con el pedido en `RECHAZADA` y `motivoRechazo` guardado (`reserva.motivo_rechazo`; `chk_reserva_motivo_rechazo` lo exige).
- `motivo` obligatorio, de 10 a 300 caracteres sin contar espacios al inicio ni al final → si no, 400.
- Desde `VENCIDA`, o con `venceEn` pasado → 409 "La reserva ya venció".
- Solo desde `PENDIENTE` o `CONFIRMADA`. Desde `LISTA` o un estado final → 409 "No se puede rechazar un pedido {estado}". (Desde `LISTA` el comprador ya puede estar en camino.)
- No toca el stock. Sus unidades vuelven a la cantidad disponible.
- Envía un correo al comprador con el motivo (ver "Correos").

Errores: 400 (`motivo` ausente, muy corto o muy largo), 401, 403, 404, 409 (estado que no se puede rechazar o reserva vencida).

### Reservas vencidas y recordatorio — H84
No es un endpoint. Un proceso programado (`VencerReservasJob`, `@Scheduled` con zona `America/Lima`, como `AlertaStockJob`) corre **cada 15 minutos** (`app.reservas.vencer.cron`, por defecto `0 */15 * * * *`) y **una vez al arrancar** la API, porque el plan gratis de Render se duerme y reinicia. Se apaga con `app.reservas.vencer.habilitada=false` (lo usan las pruebas que levantan la aplicación con la base real).
1. **Vencer:** pasa a `VENCIDA` las reservas en `PENDIENTE`, `CONFIRMADA` o `LISTA` con `vence_en <= now()`, en **una sola transacción**: primero las bloquea con `select ... for update skip locked` (como máximo **500** por ejecución, de la más antigua a la más nueva) y después las actualiza. `skip locked` salta las que un dueño o un comprador está cambiando en ese momento: esa petición ya responde 409 "La reserva ya venció" y la reserva vence en la siguiente ejecución. Si quedan más de 500, siguen en la siguiente; mientras tanto ya no apartan unidades (sección 9). Usa el índice `idx_reserva_vence_en`. No toca el stock (sus unidades vuelven a la cantidad disponible). No envía correo: el estado se ve en la app.
   - Por cada reserva vencida se guarda la notificación `RESERVA_VENCIDA` para el dueño (sección 12), **después del commit** y en su propia transacción, con el mismo mecanismo de H103. Si falla, la reserva queda `VENCIDA` igual.
   - En el log solo queda cuántas vencieron (ningún dato del comprador ni del producto).
2. **Recordar (fuera del alcance de este sprint, aún no existe):** a las reservas `LISTA` con `recordatorio_enviado = false` y `vence_en` entre ahora y ahora + 6 h, les envía el recordatorio y pone `recordatorio_enviado = true`. Se marca aunque el correo falle, para no reintentar cada 5 minutos (solo queda el aviso en el log).

Como el proceso corre cada 15 minutos, una reserva puede verse con su estado anterior hasta 15 minutos después de `venceEn`; por eso los endpoints de cambio de estado revisan `venceEn` por su cuenta (409 "La reserva ya venció"), y lo disponible y las reglas de reservas activas no cuentan las que ya pasaron `venceEn`.

### Correos — H82, H83, H84
No hay endpoint. Se usa el mismo `CorreoService` de las alertas: texto plano por SMTP (Resend), desde `MAIL_FROM`. Igual que en H61, se envían **después del commit y en segundo plano** (`@TransactionalEventListener(AFTER_COMMIT)` + `@Async`): no hacen más lenta la respuesta y no sale ningún correo si la transacción se deshace. Con `MAIL_HOST` vacío no se envía nada y solo queda el asunto en el log. Las fechas del correo van en hora de Lima (`dd/MM/yyyy HH:mm`) y los precios como `S/ 4.40`.

Todos los correos de la API salen en texto y HTML (`multipart/alternative`) con el mismo contenido; el HTML es solo presentación (se arma desde el texto con `PlantillaCorreo`) y, si no se puede armar, sale solo el texto.

**Si el correo falla**, la reserva y el cambio de estado siguen funcionando: ya están guardados y la respuesta ya salió. El error solo va al log; no se reintenta ni se devuelve error al cliente.

**Como máximo 3 correos por reserva.** Solo estos tres:

| Correo | Para | Cuándo | Asunto de ejemplo | Lleva |
|---|---|---|---|---|
| Nueva reserva (H82) | Dueño (correo del usuario de la botica) | `POST /reservas` | "Nueva reserva BC-7K2QXM: Paracetamol Genérico x 2" | Código, producto y presentación, cantidad, precio unitario, total, nombre del comprador (`"Carlos R."`), fecha de la reserva, vence en, y que la atienda desde "Pedidos" en la web. **Sin** correo ni teléfono del comprador |
| Lista o rechazada (H83) | Comprador | El dueño la pasa a `LISTA` o la rechaza (`RECHAZADA`) | `LISTA`: "Tu reserva BC-7K2QXM está lista para recoger". `RECHAZADA`: "Tu reserva BC-7K2QXM fue rechazada" | Código, estado nuevo en palabras, producto y presentación, cantidad, total, nombre, dirección, distrito y teléfono de la botica. En `LISTA`: hasta cuándo puede recoger (`venceEn`). En `RECHAZADA`: el motivo |
| Recordatorio (H84) | Comprador | Faltan 6 h o menos para que venza una reserva `LISTA` (una sola vez, `recordatorio_enviado`) | "Tu reserva BC-7K2QXM vence hoy a las 15:30" | Código, producto, cantidad, total, datos de la botica y la hora de vencimiento |

**No se envían correos** cuando la reserva pasa a `CONFIRMADA`, `ENTREGADA`, `CANCELADA` ni `VENCIDA`: el comprador ve el estado en la app y el dueño en la web.

Una reserva que llega a recogerse usa los 3 (nueva, lista y recordatorio); una rechazada usa 2 (nueva y rechazada). **La cuenta:** Resend permite 100 correos al día para todo el equipo; con 3 por reserva son unas 33 reservas al día (100 ÷ 3 = 33.3), **sin contar** los correos de verificación, de recuperación de contraseña y de alertas de precio, que salen del mismo límite.

### Notas para el backend (secciones 9 a 11)
- `SecurityConfig` hoy pide `DUENO_BOTICA` para todo `/boticas/**`. Las reglas de las reseñas (sección 11) deben ir **antes** de esa línea: `GET /boticas/{id}/resenas` público y `PUT /boticas/{id}/resenas/mia` con `COMPRADOR`. `/reservas/**` va con `COMPRADOR`; `/pedidos/**` y `/resenas/**` con `DUENO_BOTICA`.
- El CORS de la web (`corsConfigurationSource`) no incluye `PATCH`; hay que agregarlo para `PATCH /pedidos/...`.
- El 403 por rol sale del `accessDeniedHandler` con el formato de error de siempre.

### Decisiones a confirmar con Alexander (sección 10)
1. **Plazo de 48 h** para recoger, contado desde que pasa a `LISTA`.
2. **El stock se descuenta al pasar a `ENTREGADA`** (no al crear ni al confirmar), con un `update` condicionado que queda como respaldo; si no alcanza, 409.
3. **Validación al confirmar:** al pasar a `CONFIRMADA`, stock − otras reservas activas debe alcanzar para el pedido; si no, 409 y sigue en `PENDIENTE` (el dueño lo rechaza con un motivo).
4. **Sin saltos:** no se puede ir de `PENDIENTE` o `CONFIRMADA` directo a `ENTREGADA`.
5. **Rechazo solo desde `PENDIENTE` o `CONFIRMADA`**, no desde `LISTA`.
6. **Proceso cada 5 minutos** para vencer y recordar; el recordatorio se marca como enviado aunque falle el correo.
7. **Correos: máximo 3 por reserva** (nueva al dueño, `LISTA` o `RECHAZADA` al comprador, y el recordatorio). Ninguno en `CONFIRMADA`, `ENTREGADA`, `CANCELADA` ni `VENCIDA`. Si un correo falla, la reserva o el cambio de estado siguen igual (solo log). Alcanza para unas 33 reservas al día, sin contar verificación, recuperación y alertas de precio.
8. **`compradorNombre`** con nombre de pila más la inicial del apellido (`"Carlos R."`), igual que `autor` en las reseñas.
9. **`stockActual`** en el pedido y **máximo 100** pedidos en la lista, sin paginación.
10. **Stock comprometido (13/11/2026, H79, H80):** el dueño no puede comprometer stock que no tiene; aceptar un pedido sin stock sería engañar al comprador. Unidades comprometidas = suma de `cantidad` de las reservas `CONFIRMADA` y `LISTA`. Solo se confirma si lo disponible alcanza (si no, 409 y se rechaza con motivo); `PUT /productos/{id}` y la carga masiva no dejan el stock por debajo de lo comprometido (409, o error de esa fila en la carga masiva). El pedido trae `disponible` (solo en `PENDIENTE`) para avisar antes de confirmar. Con esto `LISTA` y `ENTREGADA` tienen el stock garantizado y la validación al entregar queda solo como respaldo. Mensaje del 409 en singular o plural: "Tienes 1 unidad comprometida…" o "Tienes {n} unidades comprometidas…". `disponible` nunca es negativo: si la resta da menos de 0, se devuelve 0.
11. **Baja de un producto con pedidos (14/11/2026, H79, H80):** `DELETE /productos/{id}` responde 409 "No puedes dar de baja un producto con pedidos confirmados o listos para recoger. Atiéndelos o recházalos primero." si el producto tiene reservas `CONFIRMADA` o `LISTA` (el dueño ya se comprometió con el comprador). Las `PENDIENTE` no bloquean la baja, pero al dar de baja el producto ya no se pueden confirmar: el dueño las rechaza con un motivo.
12. **Condición de venta en el pedido (20/11/2026, H72):** el pedido trae `condicionVenta` (la actual del medicamento enlazado, `null` si no está enlazado) para que el dueño sepa que debe pedir la receta. No cambia los estados ni las validaciones de esta sección: la receta la revisa el químico farmacéutico al entregar, y si el comprador no la trae, el dueño no entrega: la reserva `LISTA` vence sola a las 48 h (H84), porque desde `LISTA` no se puede rechazar. Ver la decisión 8 de la sección 9.

---

## 11. Reseñas de boticas

Calificación de 1 a 5 estrellas con comentario opcional. Una reseña por comprador y botica (`uq_resena_usuario_botica`). El dueño puede responderla. El administrador las modera desde Django (H89).

**Formato de una reseña en la lista:**
```json
{
  "id": 8,
  "autor": "Carlos R.",
  "estrellas": 4,
  "comentario": "Me atendieron rápido y tenían todo.",
  "respuesta": "¡Gracias, Carlos! Te esperamos.",
  "respondidaEn": "2026-11-14T10:00:00.123456Z",
  "creadoEn": "2026-11-13T18:20:00.123456Z",
  "actualizadoEn": "2026-11-13T18:20:00.123456Z"
}
```
- `autor`: **nombre de pila más la inicial del apellido**, la misma regla que `compradorNombre` en los pedidos (sección 10): la primera palabra de `usuario.nombre`, un espacio, la primera letra de la segunda palabra en mayúscula y un punto (`"Carlos Ramírez"` → `"Carlos R."`). Si `usuario.nombre` tiene una sola palabra, sale solo esa. Nunca el apellido completo, el correo ni el id del usuario. Si la cuenta se eliminó (H19), sale `"Usuario eliminado"`.
- `comentario`, `respuesta` y `respondidaEn` son `null` si no hay.

### `PUT /boticas/{id}/resenas/mia` 🔒 — H85, H86
Solo `COMPRADOR`. Crea la reseña del comprador para esa botica o, si ya tiene una, la actualiza (H86).
```json
// Request
{ "estrellas": 4, "comentario": "Me atendieron rápido y tenían todo." }
```
```json
// 201 Created (200 OK si ya tenía reseña y se actualizó)
{
  "id": 8,
  "boticaId": 2,
  "estrellas": 4,
  "comentario": "Me atendieron rápido y tenían todo.",
  "respuesta": null,
  "respondidaEn": null,
  "oculta": false,
  "creadoEn": "2026-11-13T18:20:00.123456Z",
  "actualizadoEn": "2026-11-13T18:20:00.123456Z"
}
```
- La botica debe existir y estar `APROBADO` → si no, 404.
- `estrellas` obligatorio, entero de 1 a 5 → si no, 400.
- `comentario` opcional, hasta 500 caracteres. Se quitan los espacios al inicio y al final; vacío se guarda como `null`. Si en una actualización no se envía, queda en `null`.
- **Reserva entregada (propuesta):** el comprador debe tener al menos una reserva `ENTREGADA` de un producto de esa botica. Si no → 403 "Solo puedes reseñar boticas donde ya recogiste una reserva". Evita reseñas falsas.
- Al actualizar se conserva la respuesta del dueño. Si el administrador la ocultó, sigue oculta aunque el comprador la edite (`oculta` le avisa que no se muestra).

Errores: 400 (`id` no numérico, `estrellas` fuera de 1 a 5 o `comentario` de más de 500 caracteres), 401, 403 (el rol no es `COMPRADOR` o no tiene una reserva entregada en esa botica), 404 (la botica no existe o no está aprobada).

### `GET /boticas/{id}/resenas?page=0` — H87
Público (no necesita token). Promedio, total y lista paginada de las reseñas **no ocultas**, de la más reciente a la más antigua (por `creadoEn`).

| Parámetro | Valores | Por defecto |
|---|---|---|
| `page` | Número de página, desde 0 | 0 |

Páginas de 10 reseñas.
```json
// 200 OK
{
  "boticaId": 2,
  "promedio": 4.3,
  "total": 12,
  "page": 0,
  "totalPages": 2,
  "resenas": [
    { "id": 8, "autor": "Carlos R.", "estrellas": 4, "comentario": "Me atendieron rápido y tenían todo.",
      "respuesta": "¡Gracias, Carlos! Te esperamos.", "respondidaEn": "2026-11-14T10:00:00.123456Z",
      "creadoEn": "2026-11-13T18:20:00.123456Z", "actualizadoEn": "2026-11-13T18:20:00.123456Z" }
  ],
  "miResena": null
}
```
- `promedio`: de las reseñas no ocultas, con 1 decimal; `null` si `total` es 0. `total` y `totalPages` tampoco cuentan las ocultas.
- Una página después de la última → 200 con `resenas: []`.
- `miResena` (propuesta): si la petición trae token de `COMPRADOR` y tiene reseña en esa botica, va con el formato de `PUT /boticas/{id}/resenas/mia` (incluida `oculta`), para que la app rellene el formulario de edición. Si no, `null`. Sin token o con otro rol, siempre `null`.

Errores: 400 (`id` o `page` no numérico, o `page` negativo), 404 (la botica no existe o no está aprobada).

### `PUT /resenas/{id}/respuesta` 🔒 — H88
Solo `DUENO_BOTICA`, y solo sobre reseñas de **su** botica (sale del token).
```json
// Request
{ "respuesta": "¡Gracias, Carlos! Te esperamos." }
```
Respuesta: 200 con la reseña (formato de la lista).
- `respuesta` obligatoria, de 1 a 500 caracteres sin contar espacios al inicio ni al final → si no, 400.
- Guarda `respuesta` y `respondida_en = now()` juntas (`chk_resena_respuesta`). Volver a enviarla reemplaza la anterior y actualiza `respondidaEn`. En este sprint no se puede borrar una respuesta.
- Una reseña oculta por el administrador no se puede responder → 404.

Errores: 400 (`id` no numérico o `respuesta` vacía o de más de 500), 401, 403 (el rol no es `DUENO_BOTICA`), 404 (no tiene botica, la reseña no existe, es de otra botica o está oculta).

### Moderación — H89
No es un endpoint de esta API. El administrador oculta reseñas desde el panel Django: pone `oculta = true` con un `motivo_ocultamiento` obligatorio (`chk_resena_motivo_ocultamiento`). Una reseña oculta no aparece en `GET /boticas/{id}/resenas`, no cuenta en `promedio` ni en `total`, y el dueño no puede responderla. El autor la sigue viendo en `miResena`, con `oculta: true`.

### Decisiones a confirmar con Alexander (sección 11)
1. **Reseña solo con una reserva `ENTREGADA`** en esa botica (403 si no). Es la decisión más importante: sin ella cualquiera puede calificar cualquier botica.
2. **`PUT` que crea o actualiza** (201 o 200) en lugar de `POST` + `PUT` separados.
3. **Páginas de 10 desde `page=0`**, ordenadas de la más reciente a la más antigua.
4. **`GET` público** y con `miResena` cuando viene token de comprador (evita un endpoint más para la app).
5. **`autor` con nombre de pila más la inicial del apellido** (`"Carlos R."`), la misma regla que `compradorNombre` en los pedidos.
6. **Reseñas de cuentas eliminadas** se conservan con autor `"Usuario eliminado"`.
7. **Editar no quita el ocultamiento** y las reseñas ocultas no se pueden responder.

---

## 12. Notificaciones del dueño (rol `DUENO_BOTICA`) — H103

Avisos dentro de la web del dueño cuando pasa algo con las reservas de su botica: llega una nueva, el comprador la cancela o vence sin entregarse. Se ven en la campana del panel. No son push (H102) ni correo: los correos siguen siendo los de la sección 10 ("Correos") y no cambian.

**Son avisos del momento: plazo de 7 días.** La lista y el contador solo consideran las notificaciones de los últimos 7 días (`creado_en > now() - interval '7 days'`, con la hora de la base). Al pasar el plazo el aviso deja de verse, leído o no, pero **el pedido sigue en "Pedidos"** (`GET /pedidos`, sección 10). La fila no se borra.

Todos los endpoints piden token de `DUENO_BOTICA` (otro rol → 403). El dueño solo ve **sus** notificaciones (`notificacion.usuario_id` = usuario del token). Un dueño que todavía no registró botica no tiene notificaciones: recibe `200` con `[]` o `{ "total": 0 }`, no 404.

**Formato de una notificación:**
```json
{
  "id": 31,
  "tipo": "NUEVA_RESERVA",
  "titulo": "Nueva reserva BC-7K2QXM",
  "mensaje": "Amoxil x 3 · S/ 72.00 · Requiere receta médica",
  "pedidoId": 15,
  "leida": false,
  "creadoEn": "2026-11-22T15:30:00.123456Z"
}
```
- `pedidoId`: la reserva a la que se refiere (`notificacion.reserva_id`). Se abre con `GET /pedidos/{pedidoId}`; en la web lleva a "Pedidos" con ese pedido a la vista.
- `titulo` y `mensaje` se guardan **ya escritos** al crear la notificación: si después cambia el producto o el pedido, el texto no cambia (dice lo que pasó en ese momento).
- **Ningún dato del comprador**, ni siquiera el nombre corto: quién reservó se ve en el pedido (`compradorNombre`, sección 10). Así, si el comprador elimina su cuenta (H19), no queda nada suyo en las notificaciones.

### Tipos

| `tipo` | Cuándo se crea | `titulo` | `mensaje` | Lleva a |
|---|---|---|---|---|
| `NUEVA_RESERVA` | `POST /reservas` (H72) | "Nueva reserva BC-7K2QXM" | "Amoxil x 3 · S/ 72.00", y si el producto pide receta, "· Requiere receta médica" | El pedido, en `PENDIENTE` |
| `RESERVA_CANCELADA` | El comprador cancela: `PATCH /reservas/{id}/cancelar` (H75), o elimina su cuenta con reservas activas (`DELETE /usuarios/me`, H19) | "Reserva cancelada BC-7K2QXM" | "Amoxil x 3 · S/ 72.00" | El pedido, en `CANCELADA` |
| `RESERVA_VENCIDA` | El proceso de H84 la pasa a `VENCIDA` | "Reserva vencida BC-7K2QXM" | "Amoxil x 3 · S/ 72.00" | El pedido, en `VENCIDA` |

- `mensaje`: nombre comercial del producto, la cantidad y el total de la reserva (`cantidad × precio_unitario`), con el precio como en los correos (`S/ 72.00`), separados por " · ".
- **Receta (H72), solo en `NUEVA_RESERVA`**, que es cuando el dueño prepara el pedido. Sale de la `condicionVenta` del pedido en ese momento: `CON_RECETA` agrega "· Requiere receta médica"; con `SIN_RECETA` o `null` no se agrega nada. Una reserva `RECETA_RETENIDA` no puede crearse (`POST /reservas` responde 409, sección 9).
- **`RESERVA_VENCIDA`** la crea el proceso de H84 (sección 10) por cada reserva que pasa a `VENCIDA`. Lleva el mismo `mensaje` que las otras y tampoco tiene datos del comprador.
- **No hay notificación** cuando el dueño cambia el estado él mismo (`CONFIRMADA`, `LISTA`, `ENTREGADA`, `RECHAZADA`): lo acaba de hacer. Por eso `EstadoPedidoCambiado` (H83) no crea notificaciones.

### Cuándo se guarda
- **Después del commit de la reserva, en una transacción aparte.** Un listener `@TransactionalEventListener(phase = AFTER_COMMIT)`, **sin `@Async`**, guarda la notificación en una transacción nueva (`@Transactional(propagation = REQUIRES_NEW)`).
- **Si falla, la reserva o la cancelación no se ven afectadas:** ya están guardadas. El listener **captura cualquier error** y solo lo registra en el log (sin datos del comprador). No lo deja salir, porque Spring lo atraparía (al cliente no le llega como 500) pero escribiría en el log su mensaje y toda la traza, que podrían traer datos: el listener solo registra el tipo, el id de la reserva y la clase del error. No se reintenta: esa reserva se queda sin su aviso, pero se ve igual en "Pedidos".
- **Sin duplicados:** una sola notificación por reserva y tipo (índice único `uq_notificacion_reserva_tipo`). Si el mismo evento llegara dos veces, el segundo `insert` falla por el índice y solo queda en el log.
- **Los correos no cambian:** siguen saliendo después del commit y en segundo plano (`AFTER_COMMIT` + `@Async`, sección 10), y no dependen de la notificación ni la notificación de ellos.
- **De dónde sale cada una:**
  - `NUEVA_RESERVA`: del evento `ReservaCreada` que ya publica `ReservaService.crear`.
  - `RESERVA_CANCELADA`: hoy `ReservaService.cancelar` **no publica ningún evento**. Al hacer el código se agrega `ReservaCancelada(reservaId)` ahí, después de pasar a `CANCELADA`.
  - `RESERVA_VENCIDA`: del evento `ReservaVencida(reservaId)` que publica `VencimientoReservasService` por cada reserva que pasa a `VENCIDA`, dentro de su transacción.
- La notificación es para el dueño de la botica del producto: `reserva.producto_id → producto.botica_id → botica.usuario_id`.

### `GET /notificaciones?soloNoLeidas=true` 🔒 — H103
Notificaciones del dueño **de los últimos 7 días**, de la más reciente a la más antigua (por `creadoEn`, y a igual fecha por `id`), **máximo 50**. `soloNoLeidas` es opcional (por defecto `false`).
```json
// 200 OK
[
  { "id": 32, "tipo": "RESERVA_CANCELADA", "titulo": "Reserva cancelada BC-7K2QXM",
    "mensaje": "Amoxil x 3 · S/ 72.00", "pedidoId": 15, "leida": false,
    "creadoEn": "2026-11-22T16:05:00.123456Z" },
  { "id": 31, "tipo": "NUEVA_RESERVA", "titulo": "Nueva reserva BC-7K2QXM",
    "mensaje": "Amoxil x 3 · S/ 72.00 · Requiere receta médica", "pedidoId": 15, "leida": true,
    "creadoEn": "2026-11-22T15:30:00.123456Z" }
]
```
Sin notificaciones en ese plazo → `200` con `[]`. La consulta usa el índice `idx_notificacion_usuario_fecha`.
Errores: 400 (`soloNoLeidas` no es `true` ni `false`), 401 (sin token), 403 (el rol no es `DUENO_BOTICA`).

### `GET /notificaciones/no-leidas/total` 🔒 — H103
Para el número sobre la campana. La web lo consulta **cada 30 segundos** mientras el panel está abierto (y al volver a la pestaña); es una sola cuenta sobre el índice `idx_notificacion_no_leidas`, sin traer filas.
```json
// 200 OK
{ "total": 3 }
```
Cuenta las no leídas **de los últimos 7 días**, el mismo plazo que la lista: así el número nunca incluye avisos que ya no se ven. No tiene el límite de 50. Con más de 9, la web muestra "9+".
Errores: 401 (sin token), 403 (el rol no es `DUENO_BOTICA`).

### `PATCH /notificaciones/{id}/leida` 🔒 — H103
Marca una notificación como leída. Responde `204` sin cuerpo, también si ya estaba leída.
Errores: 400 (`id` no numérico), 401 (sin token), 403 (el rol no es `DUENO_BOTICA`), 404 "La notificación no existe" (no existe **o es de otro usuario**: mismo código y mismo mensaje, para no revelar si existe).

### `PATCH /notificaciones/leidas` 🔒 — H103
Marca como leídas todas las notificaciones del dueño, **también las de más de 7 días, a propósito**: ya no se ven, pero así ninguna queda pendiente en la base. Responde `204` sin cuerpo, también si no tenía ninguna sin leer.
Errores: 401 (sin token), 403 (el rol no es `DUENO_BOTICA`).

### Inicio del dueño: alcanza con lo que ya existe
No hace falta un endpoint de resumen. La pantalla de Inicio arma sus 4 números con endpoints que ya existen, al abrirla (no cada 30 s). Solo **pedidos pendientes** y **por recoger hoy** se vuelven a pedir cuando sube el contador de no leídas (`GET /notificaciones/no-leidas/total`); stock bajo y calificación quedan como se cargaron:

| Dato | Endpoint | Cómo se obtiene |
|---|---|---|
| Pedidos pendientes | `GET /pedidos?estado=PENDIENTE` (H77) | Cantidad de elementos. La lista trae como máximo 100: con 100, la web muestra "100+" |
| Por recoger hoy | `GET /pedidos?estado=LISTA` (H77) | Los que tienen `venceEn` con fecha de hoy en hora de Lima (`America/Lima`) |
| Productos con stock bajo | `GET /boticas/mia/productos?stockBajo=true` (H12) | Cantidad de elementos |
| Calificación promedio | `GET /boticas/mia` (H5) para el `id` y luego `GET /boticas/{id}/resenas?page=0` (H87) | `promedio` y `total` (`promedio` es `null` sin reseñas) |

Si más adelante el Inicio se vuelve lento o hace falta contar más de 100 pendientes, se propondrá `GET /boticas/mia/resumen`, actualizando primero este contrato.

### Notas para el backend (sección 12)
- `SecurityConfig`: `/notificaciones/**` con `DUENO_BOTICA`. El CORS ya permite `PATCH` (se agregó para `/pedidos`).
- La tabla es `notificacion` (`database/v7_notificaciones.sql`). Solo la API escribe en ella; Django no la usa.
- `ReservaCancelada` se agrega en `ReservaService.cancelar` cuando se haga el código; el cambio es mínimo y lo revisa Alexander en el PR.
- No se borran notificaciones en este sprint: la lista muestra como máximo las 50 más recientes de los últimos 7 días. Borrar las de **más de 30 días** queda para una tarea programada futura.

---

## 13. Salud del servicio

### `GET /salud`
Público, sin token. Lo usa Render como health check: si responde 200, el proceso está vivo y atiende peticiones.
```json
// 200 OK
{ "estado": "OK" }
```
- **No consulta la base ni ningún servicio externo:** si Supabase falla un momento, Render no debe reiniciar la API por eso. Un 200 no significa que la base responda.
- Sin datos internos: ni versión, ni configuración, ni nombres de servicios.
- La web y la app no lo necesitan. Solo `GET`: con otro método y sin token responde 401.

---

## Usuarios de prueba (seed.sql)

Contraseña de todos: `Boti2026!`

| Correo | Rol | Situación |
|---|---|---|
| rosa@boticompara.nissidev.dev | DUENO_BOTICA | Botica Salud Total — APROBADO |
| jorge@boticompara.nissidev.dev | DUENO_BOTICA | FarmaVida — APROBADO |
| lucia@boticompara.nissidev.dev | DUENO_BOTICA | Botica Nueva Era — RECHAZADO (para probar la corrección, H7) |
| carlos@boticompara.nissidev.dev | COMPRADOR | Para probar el móvil |

Búsqueda de prueba: `q=paracetamol&tipo=principio` debe devolver 4 resultados, el primero a S/ 2.20.
