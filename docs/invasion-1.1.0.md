# BloodMoonPlus 1.1.0 · Invasión Carmesí

La actualización usa Java 25 y mantiene la API mínima declarada de Paper 26.2. Al actualizar a la configuración v7 se guarda una copia previa. Los valores predeterminados de la v6 pasan de 16 a 5 en la primera oleada, de 16 a 15 en las siguientes como máximo y de 40 a 50 en solitario. Se retiran `horde.max-alive-total` y `horde.min-per-player-wave`. Se conservan los valores personalizados, sujetos a los nuevos máximos.

## Comandos

| Comando | Función |
|---|---|
| `/luna tienda` | Muestra el saldo y pide confirmación antes de cobrar. Requiere una ranura libre. |
| `/luna bestiario` | Describe las diez mutaciones. Pulsa un jefe para ver sus habilidades y, en el Nether y el End, su botín. |
| `/luna misiones` | Objetivo personal y objetivo compartido del mundo actual. |
| `/luna stats` | Saldo, bajas, jefes y racha en ese mundo. |
| `/luna top` | Diez mayores recuentos históricos de bajas desde esta actualización. |
| `/luna debug` | Con permiso bloodmoon.admin muestra TPS, criaturas contabilizadas, lotes y presupuesto. |

## Combate

Cada jugador empieza con **5, 7, 9, 11, 13 y 15** enemigos por oleada y sigue con 15. Por defecto hay una oleada cada 18 segundos. El progreso es individual y avanza cuando aparece al menos un enemigo. El terreno y los huecos disponibles pueden reducir el número real. Si nadie muere, un jugador solo acumula 5, 12, 21, 32, 45 y finalmente 50.

Las hordas y los refuerzos de jefes tienen un máximo de **50 por jugador solo**. El límite baja a **35 por integrante** si dos jugadores elegibles del mismo equipo de Minecraft (`/team`) están en el mismo mundo a 12 bloques o menos en 3D y ambos han dañado criaturas de la Luna durante los últimos 20 segundos. Dos suman 70 y tres suman 105. Cada uno conserva su propio cupo. Los jefes tienen un cupo aparte.

Al formar equipo, el recuento periódico retira el exceso sin botín en unos dos segundos. Al separarse o dejar de combatir, el cupo vuelve a 50 y las oleadas siguientes lo rellenan gradualmente. El radio y la ventana de combate se ajustan con `horde.group-radius` y `horde.group-combat-seconds`.

No hay límite global de mobs activos. Un servidor con 100 jugadores separados puede llegar a 5000 criaturas del evento. Vigila los TPS con `/luna debug`. La cola admite un lote pendiente por participante y alterna grupos de hasta cuatro. La cola tiene un presupuesto de 16 intentos por tick, 8 por debajo de 18 TPS y 4 por debajo de 16 TPS. Los jefes, las habilidades y el comando dirigido a un jugador se gestionan aparte.

La horda terrestre busca suelo seco a 3–4 bloques. Al nadar o ir en barco se permite una orilla desde 1,5 bloques. Si no existe un lugar válido, una cuenta regresiva avisa de los rayos cada tres segundos. Cada impacto aplica 12 puntos de daño base. `horde.water-lightning.damage: 0` desactiva el daño. El daño final depende del equipo y de otros plugins.

Las torres y los espacios cerrados se detectan mediante el terreno y la luz. Los cazadores aéreos y los espectros duran hasta 20 segundos. El tejedor usa lentitud y partículas de telaraña sin colocar bloques. Para desactivar estos cazadores establece `invasion.anti-shelter` en false. La protección de terreno incluye las explosiones de los jefes con `event.protect-terrain` activo.

| Oleada del ciclo | Cambio |
|---|---|
| 1–4 y ordinarias | Probabilidad base de mutar del 20 % |
| 5 | Élite con más vida |
| 6–9 | Mutación garantizada |
| 10 | El primer enemigo terrestre de cada lote de jugador es un minijefe |
| 15 | Oscuridad durante 10 segundos |
| 20 | Esqueletos si están disponibles en la lista de mobs |
| 25 | Tormenta carmesí, rayo visual y debilidad |
| 30 | Capitanes que refuerzan a otros enemigos |

El ciclo se repite con un 10 % adicional de vida por vuelta, hasta un 50 %. Se ajusta con `invasion.cycle-growth` y `invasion.max-growth`. Las oleadas manuales no hacen avanzar el ciclo.

## Progreso

Cada baja válida da un fragmento y cada jefe da 20. Los resucitados no dan fragmentos ni cuentan para las misiones. Las metas iniciales son 25 bajas personales por 15 fragmentos y 150 del mundo por 25 para cada colaborador elegible presente. Cada cinco oleadas hay un cofre de suministros en terreno seco durante un minuto. El primer jugador elegible que lo abra recibe diez fragmentos, dos manzanas doradas y ocho filetes. El cofre es una entidad temporal.

Sobrevivir a un final natural sin abandonar el mundo, morir ni quedar inactivo, con al menos 120 segundos de participación, concede cinco fragmentos por noche consecutiva hasta 50. El umbral de inactividad es de 180 segundos. El saldo, las bajas y las rachas se guardan en data.yml. Las misiones, los temporizadores de participación y el número de oleada son de la sesión en memoria y se reinician al reiniciar el servidor.

La tienda ofrece una manzana dorada por 15 fragmentos y dos espadas con efectos exclusivos del plugin. Sed de sangre cuesta 90 y cura el 15 % del daño directo hasta dos puntos cada 0,65 segundos. Veredicto cuesta 120 y aumenta el daño un 35 % al atacar criaturas lunares con 30 % de vida o menos. Los efectos se guardan como datos del objeto y se activan en combate durante la Luna. Precios en `invasion.shop`.

## Agenda

Se conserva el calendario semanal. Para usar el sorteo por noche cambia `schedule.mode` a `random-night` y ajusta `invasion.night-chance` entre 0 y 1. El valor inicial equivale al 20 %. En modo global se toma el primer mundo normal de la lista como reloj y se realiza una sola tirada para el conjunto.

## Pruebas de aceptación en Paper

- Iniciar una Luna en tierra con dos jugadores juntos y revisar el espacio de aparición de arañas y esqueletos del Wither.
- Entrar en aguas profundas en barco y a nado. Comprobar el aviso, la repetición de rayos y su cancelación al acercarse a la orilla.
- Confirmar compras con saldo exacto, inventario lleno y doble clic. Verificar el saldo tras reiniciar.
- Probar misiones, cofre, efectos de armas y menús en Java y Bedrock con Geyser.
- Desconectarse y volver, cambiar de mundo y completar dos noches consecutivas. Revisar las recompensas y la inactividad.
- Medir TPS, MSPT y tráfico con 50 y 100 jugadores. Comprobar la cola con `/luna debug` y cancelarla con `/luna killmobs`.

## Nether y End

Con `event.global: true`, la Luna programada incluye el Nether y el End cargados aunque al comienzo nadie haya cruzado el portal. Si se carga una dimensión durante una Luna global, se incorpora con la misma hora de fin. Si `schedule.skip-if-no-players` está activo y todo el grupo está vacío, no arranca. Se respetan las listas explícitas de mundos. Para la agenda aleatoria global se usa la noche del primer mundo normal como reloj común. Se mantienen los ciclos de luz propios del Nether y del End.

Los perfiles se seleccionan según el entorno que informa Paper. Al arrancar por primera vez se crea `plugins/BloodMoonPlus/dimensions.yml` sin reemplazar `bosses.yml`. Edita los pesos, nombres, salud, equipamiento, habilidades y horarios allí. Usa `/luna reload` para cargar los cambios. El calendario de jefes se planifica al comenzar la siguiente Luna.

| Dimensión | Variantes nativas | Oleada 20 |
|---|---|---|
| Nether | Guardia del Bastión, Segador de Ceniza, Ascua Errante, Ballestero del Abismo y Colmillo de Basalto | Blazes |
| End | Centinela del Vacío, Errante del Coro, Ácaro de Fisura, Parásito de Obsidiana y Custodio de Púrpura | Endermites |

| Minuto | Nether | End |
|---|---|---|
| 1 | Duque del Bastión · `duque_del_bastion` | Matriarca de Fisuras · `matriarca_de_fisuras` |
| 6 | Sol de Escoria · `sol_de_escoria` | Oráculo del Coro · `oraculo_del_coro` |
| 12 | Soberano de Ceniza · `sire_de_ceniza` | Regente del Vacío · `regente_del_vacio` |

El minuto indica desde cuándo puede salir cada jefe. Aparece en la siguiente oleada con un jugador elegible y espacio disponible. Si llegan varios jefes atrasados, se libera uno por oleada. Los seis tienen botín propio y una segunda fase. El bestiario muestra la dimensión y el identificador de cada jefe. Los perfiles dimensionales usan criaturas nativas de Paper incluso si la superficie usa MythicMobs. El modo de jefes NONE sigue desactivándolos.

Para probar, inicia `/luna start` con el modo global activo. Desde el Nether usa `/luna boss duque_del_bastion TuUsuario`. En el End prueba `/luna boss regente_del_vacio TuUsuario`. Comprueba que un jefe de otra dimensión sea rechazado. Los enemigos de la Luna no deben cruzar portales ni modificar el terreno protegido.

## Reinicios y recompensas

- Al reiniciar, se conservan los jefes pendientes y en espera, las muertes, las descalificaciones y la dificultad de la sesión. Una sesión guardada con una versión anterior solo puede recuperar los datos que ya existían en el archivo.
- Si el servidor estaba en Pacífico, recupera esa dificultad al cerrar la Luna. El multiplicador de `/luna difficulty` se guarda al ejecutar el comando.
- Durante la misma Luna, un jefe recupera su fase y el daño de cada jugador cuando se vuelve a cargar su zona. Se bloquean las transformaciones de jefes. Los jefes ya invocados se retiran al apagar el servidor.
- `Boss.Rewards.RequirePlayerKiller` exige que un jugador cause el daño final para ejecutar los comandos. Cuenta el tirador de un proyectil. El botín propio del jefe y el premio por mayor daño se reparten por separado.
- El historial global cuenta a cada jugador una vez aunque cambie de dimensión. El total de muertes incluye todas las muertes.
- `%bloodmoon_drop_chance_<item>%` prioriza la tabla predeterminada de la horda y después la primera tabla que ofrece el objeto. Muestra la probabilidad base de la primera tirada a dificultad 1, sin suerte acumulada. Para mobs incluye la probabilidad de la tabla y, con una sola tirada, el consuelo. Usa `/luna chances <tabla>` para comparar tablas y consultar los porcentajes por tirada una vez superada la probabilidad base.

## Botín dimensional

Cada dimensión aporta 20 objetos. El [catálogo dimensional](../src/main/resources/dimensional-loot.yml) se instala por separado. Se mantienen los 104 objetos del catálogo base y las recompensas generales por supervivencia. El plugin reconoce los perfiles anteriores de `dimensions.yml` por tipo y nombre de variante o por ID de jefe, sin sobrescribirlos.

### Hordas

| Nether | Equipo raro | End | Equipo raro |
|---|---|---|---|
| Guardia del Bastión | Rompepuertas | Centinela del Vacío | Filo del Umbral |
| Segador de Ceniza | Hoz de Ceniza | Errante del Coro | Pasos del Errante |
| Ascua Errante | Arco de Pavesas | Ácaro de Fisura | Pico de Fisura |
| Ballestero del Abismo | Descarga del Abismo | Parásito de Obsidiana | Caparazón de Obsidiana |
| Colmillo de Basalto | Botas de Escoria | Custodio de Púrpura | Ballesta de Púrpura |

La probabilidad base de equipo raro es del 1 %. En la última fila es del 1,5 %, con otro 0,5 % para la Coraza de Basalto o el Yelmo de la Ciudad, respectivamente. El resto de las tiradas entrega Sal de las Calderas o Brasa del Bastión en el Nether y Pulpa de Coro o Esquirla de Portal en el End.

### Jefes

| Jefe | Amuleto garantizado | Legendario del jefe | Mítico por mayor daño |
|---|---|---|---|
| Duque del Bastión | Sello del Duque | Hacha del Ducado | Mandato del Duque |
| Sol de Escoria | Corazón de Escoria | Arco del Mediodía | Corona del Sol |
| Soberano de Ceniza | Juramento de Ceniza | Espada del Ocaso | Veredicto de las Brasas |
| Matriarca de Fisuras | Núcleo de Fisura | Taladro de la Colmena | Zancada del Enjambre |
| Oráculo del Coro | Ojo del Oráculo | Voz del Coro | Órbita Perfecta |
| Regente del Vacío | Signo del Vacío | Ancla del Regente | Fin del Horizonte |

El jefe entrega **un amuleto** y una tirada adicional de equipo legendario (20 %) o reservas de su dimensión (80 %). El líder de daño, si sigue conectado, recibe la **Insignia del Crisol** en el Nether o la **Insignia del Horizonte** en el End. Su segunda tirada da equipo mítico (10 %) o Lingote del Ducado o Perla del Horizonte según el mundo (90 %). Un jugador puede ganar ambos premios. Los porcentajes son de base, antes de la dificultad y la protección contra mala suerte de cada tabla.

Equipa un amuleto en la mano secundaria o en la ranura 9 de la barra rápida. Solo se activa durante la Luna de su dimensión. La mano secundaria tiene prioridad si ambos son válidos.

- El Sello del Duque y el Ojo del Oráculo reducen un 12 % el daño de ataques de la horda y los jefes.
- El Juramento de Ceniza y el Signo del Vacío aumentan un 10 % el daño de tus ataques contra ellos.
- El Corazón de Escoria otorga resistencia al fuego durante 6 segundos al matar a uno de ellos. El Núcleo de Fisura otorga velocidad I durante el mismo tiempo.

### Configuración y comprobaciones

Edita `dimensional-loot.yml` y usa `/luna reload`. Cada tabla solo admite objetos de su dimensión y usa los prefijos `nether_` o `end_`. Las asignaciones de `dimensions.yml` distinguen entre `mob_`, `jefe_` y `top_` después del prefijo. Al añadir una variante personalizada indica su tabla para distinguirla de otras del mismo tipo.

Con permisos de administración, prueba `/luna chances nether_mob_guardia`, `/luna chances end_jefe_regente_del_vacio` y `/luna chances end_top_regente_del_vacio`. Para verificar el reparto, usa dos jugadores y haz que el que dio el último golpe quede segundo en daño. Comprueba el amuleto y la insignia por separado.
