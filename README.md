# Lector de huella HID U.are.U 4500: instalación y uso en Linux

Guía para usar el lector **HID U.are.U 4500** (DigitalPersona, ID USB `05ba:000a`) en Ubuntu 26.04 (amd64) con JDK 8, Maven y Visual Studio Code.

> 💡 Este proyecto está en fase experimental, por lo que debe usarse sólo para uso personal.

## 1. Comprobar el lector

Conecta el lector y ejecuta:

```bash
lsusb | grep -i 05ba
```

Debe aparecer el ID `05ba:000a`. Si aparece otro ID, los pasos siguientes pueden no funcionar.

## 2. Instalar e inspeccionar las dependencias

### Instalación

```bash
sudo add-apt-repository universe
sudo apt update
sudo apt install libfprint-2-2 openjdk-8-jdk maven usbutils acl
```

| Paquete | Para qué sirve |
|---|---|
| `libfprint-2-2` | Controlador del lector y comparación de huellas |
| `openjdk-8-jdk` | Compilar y ejecutar con Java 8 |
| `maven` | Construir el proyecto y descargar sus dependencias |
| `usbutils` | Comando `lsusb` |
| `acl` | Comando `getfacl`, para revisar permisos |

### Inspección

```bash
# Paquetes instalados y sus versiones
dpkg -l libfprint-2-2 openjdk-8-jdk maven usbutils acl

# La librería nativa está disponible
ldconfig -p | grep libfprint

# JDK 8 instalado
ls /usr/lib/jvm/
/usr/lib/jvm/java-8-openjdk-amd64/bin/java -version

# Versión de Maven y de Java que usa
JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64 mvn -version
```

## 3. Dar permiso de acceso al lector

```bash
echo 'SUBSYSTEM=="usb", ATTR{idVendor}=="05ba", ATTR{idProduct}=="000a", TAG+="uaccess"' | sudo tee /etc/udev/rules.d/70-uareu.rules
sudo udevadm control --reload-rules
sudo udevadm trigger --subsystem-match=usb --attr-match=idVendor=05ba
```

Desconecta el lector y vuelve a conectarlo. Después revisa que la regla y el permiso estén aplicados:

```bash
cat /etc/udev/rules.d/70-uareu.rules

DISPOSITIVO=$(lsusb -d 05ba:000a | awk '{printf "/dev/bus/usb/%s/%s", $2, substr($4, 1, 3)}')
ls -l "$DISPOSITIVO"
getfacl "$DISPOSITIVO"
```

En la salida de `getfacl` debe aparecer una línea `user:TU_USUARIO:rw-`.

## 4. Configurar Visual Studio Code

Instala la extensión **Extension Pack for Java**.

En `.vscode/settings.json`:

```json
{
  "java.configuration.runtimes": [
    { "name": "JavaSE-1.8", "path": "/usr/lib/jvm/java-8-openjdk-amd64", "default": true }
  ]
}
```

En `.vscode/launch.json`:

```json
{
  "version": "0.2.0",
  "configurations": [
    {
      "type": "java",
      "name": "Ventana - enrolar",
      "request": "launch",
      "mainClass": "com.ferbo.fp.VentanaHuella",
      "args": "enrolar fulano",
      "javaExec": "/usr/lib/jvm/java-8-openjdk-amd64/bin/java"
    },
    {
      "type": "java",
      "name": "Ventana - validar",
      "request": "launch",
      "mainClass": "com.ferbo.fp.VentanaHuella",
      "args": "login fulano",
      "javaExec": "/usr/lib/jvm/java-8-openjdk-amd64/bin/java"
    }
  ]
}
```

Después ejecuta **Java: Clean Java Language Server Workspace** desde la paleta de comandos (Ctrl + Shift + P).

## 5. Probar

1. Comprueba que el proyecto compila, desde la carpeta que contiene el `pom.xml`:

   ```bash
   JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64 mvn clean compile
   ```

2. Abre esa carpeta en Visual Studio Code.
3. **Enrolar:** en **Ejecutar y depurar**, elige **Ventana - enrolar** y presiona **F5**. Se abre la ventana. Apoya y levanta el índice derecho hasta completar las 5 lecturas; la imagen de cada una aparece en pantalla. Al final se muestra `Usuario enrolado`.
4. **Validar:** elige **Ventana - validar** y presiona **F5**. Con el dedo enrolado debe mostrarse `Acceso concedido`.
5. **Rechazo:** repite la validación con otro dedo. Tras tres intentos debe mostrarse `Acceso denegado`.
6. Comprueba que la plantilla se guardó:

   ```bash
   ls -l ~/.local/share/huella_login/
   ```

Para otro usuario, cambia `fulano` en los argumentos de `launch.json`. Volver a enrolar un usuario reemplaza su huella.

## Solución de problemas

| Síntoma | Qué hacer |
|---|---|
| `Access denied (insufficient permissions)` | Repite el paso 3. Si persiste, usa la regla alternativa de abajo |
| `libfprint no detecta ningún lector` | Revisa el cable y el ID con `lsusb` |
| `Unable to load library 'fprint-2'` | Instala `libfprint-2-2` |
| La ventana no aparece | Ejecuta `VentanaHuella`, no `LectorHuellaNativo` |
| Se ejecuta con Java 11 | Revisa `javaExec` en `launch.json` |

### Regla alternativa de permisos

```bash
echo 'SUBSYSTEM=="usb", ATTR{idVendor}=="05ba", ATTR{idProduct}=="000a", MODE="0660", GROUP="plugdev"' | sudo tee /etc/udev/rules.d/70-uareu.rules
sudo usermod -aG plugdev $USER
sudo udevadm control --reload-rules
```

Cierra la sesión y vuelve a entrar. No ejecutes la aplicación con `sudo`.