package com.ferbo.fp;

import com.sun.jna.Callback;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.NativeLong;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.NativeLongByReference;
import com.sun.jna.ptr.PointerByReference;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Enrolamiento y verificación de huellas llamando a libfprint con JNA. */
public class LectorHuellaNativo implements AutoCloseable {

    public interface FPrint extends Library {
        Pointer fp_context_new();
        Pointer fp_context_get_devices(Pointer contexto);
        boolean fp_device_open_sync(Pointer lector, Pointer cancelar, PointerByReference error);
        boolean fp_device_close_sync(Pointer lector, Pointer cancelar, PointerByReference error);
        int fp_device_get_nr_enroll_stages(Pointer lector);
        Pointer fp_print_new(Pointer lector);
        void fp_print_set_finger(Pointer huella, int dedo);
        void fp_print_set_username(Pointer huella, String usuario);
        Pointer fp_device_enroll_sync(Pointer lector, Pointer plantilla, Pointer cancelar,
                Progreso progreso, Pointer datos, PointerByReference error);
        boolean fp_device_verify_sync(Pointer lector, Pointer huella, Pointer cancelar,
                Pointer alCoincidir, Pointer datos, IntByReference coincide,
                PointerByReference leida, PointerByReference error);
        boolean fp_print_serialize(Pointer huella, PointerByReference datos,
                NativeLongByReference largo, PointerByReference error);
        Pointer fp_print_deserialize(byte[] datos, NativeLong largo, PointerByReference error);
        int fp_device_retry_quark();
        Pointer fp_print_get_image(Pointer huella);
        int fp_image_get_width(Pointer imagen);
        int fp_image_get_height(Pointer imagen);
        Pointer fp_image_get_data(Pointer imagen, NativeLongByReference largo);
    }

    public interface Progreso extends Callback {
        void invoke(Pointer lector, int etapas, Pointer huella, Pointer datos, Pointer error);
    }

    public interface GLib extends Library {
        void g_free(Pointer p);
        void g_error_free(Pointer error);
    }

    public interface GObject extends Library {
        void g_object_unref(Pointer objeto);
    }

    public interface Gio extends Library {
        Pointer g_cancellable_new();
        void g_cancellable_cancel(Pointer cancelar);
    }

    private static final FPrint FP = Native.load("fprint-2", FPrint.class);
    private static final GLib GLIB = Native.load("glib-2.0", GLib.class);
    private static final GObject GOBJ = Native.load("gobject-2.0", GObject.class);
    private static final Gio GIO = Native.load("gio-2.0", Gio.class);

    private static final int INDICE_DERECHO = 7;
    private static final Path BASE =
            Paths.get(System.getProperty("user.home"), ".local/share/huella_login");

    private final Pointer contexto;
    private final Pointer lector;
    private final long segundosLimite;
    private volatile Consumer<BufferedImage> alCapturar = imagen -> { };

    public LectorHuellaNativo(long segundosLimite) throws IOException {
        this.segundosLimite = segundosLimite;
        contexto = FP.fp_context_new();
        // GPtrArray: el primer campo apunta al arreglo y el segundo es su tamaño
        Pointer lista = FP.fp_context_get_devices(contexto);
        if (lista.getInt(Native.POINTER_SIZE) == 0) {
            GOBJ.g_object_unref(contexto);
            throw new IOException("libfprint no detecta ningún lector");
        }
        lector = lista.getPointer(0).getPointer(0);
        PointerByReference error = new PointerByReference();
        if (!FP.fp_device_open_sync(lector, null, error)) {
            IOException fallo = excepcion(error);
            GOBJ.g_object_unref(contexto);
            throw fallo;
        }
    }

    /** Recibe la imagen de cada lectura (desde el hilo que usa el lector). */
    public void setAlCapturar(Consumer<BufferedImage> alCapturar) {
        this.alCapturar = alCapturar;
    }

    private void publicarImagen(Pointer huella) {
        if (huella == null) return;
        Pointer imagen = FP.fp_print_get_image(huella); // pertenece a la huella
        if (imagen == null) return;
        int ancho = FP.fp_image_get_width(imagen);
        int alto = FP.fp_image_get_height(imagen);
        NativeLongByReference largo = new NativeLongByReference();
        byte[] pixeles = FP.fp_image_get_data(imagen, largo)
                .getByteArray(0, largo.getValue().intValue());
        BufferedImage copia = new BufferedImage(ancho, alto, BufferedImage.TYPE_BYTE_GRAY);
        copia.getRaster().setDataElements(0, 0, ancho, alto, pixeles);
        alCapturar.accept(copia);
    }

    public synchronized void enrolar(String usuario, Consumer<String> mensajes)
            throws IOException {
        Path destino = ruta(usuario);
        Pointer plantilla = FP.fp_print_new(lector);
        FP.fp_print_set_finger(plantilla, INDICE_DERECHO);
        FP.fp_print_set_username(plantilla, usuario);

        int total = FP.fp_device_get_nr_enroll_stages(lector);
        Progreso progreso = (d, etapas, huella, datos, error) -> {
            publicarImagen(huella);
            mensajes.accept(error == null
                    ? "Lectura " + etapas + " de " + total + " correcta"
                    : "Repite la lectura");
        };

        mensajes.accept("Apoya y levanta el índice derecho varias veces");
        PointerByReference error = new PointerByReference();
        Pointer cancelar = GIO.g_cancellable_new();
        ScheduledExecutorService reloj = limite(cancelar);
        Pointer huella;
        try {
            huella = FP.fp_device_enroll_sync(
                    lector, plantilla, cancelar, progreso, null, error);
        } finally {
            liberar(reloj, cancelar);
        }
        if (huella == null) throw excepcion(error);
        try {
            guardar(destino, serializar(huella));
        } finally {
            GOBJ.g_object_unref(huella);
        }
    }

    /** true si la huella coincide; false tras tres intentos sin éxito. */
    public synchronized boolean validar(String usuario, Consumer<String> mensajes)
            throws IOException {
        Path origen = ruta(usuario);
        if (!Files.exists(origen)) throw new IOException("Ese usuario no está enrolado");
        byte[] datos = Files.readAllBytes(origen);
        PointerByReference error = new PointerByReference();
        Pointer huella = FP.fp_print_deserialize(datos, new NativeLong(datos.length), error);
        if (huella == null) throw excepcion(error);

        Pointer cancelar = GIO.g_cancellable_new();
        ScheduledExecutorService reloj = limite(cancelar);
        try {
            for (int intento = 1; intento <= 3; intento++) {
                mensajes.accept("Apoya el dedo (intento " + intento + " de 3)");
                IntByReference coincide = new IntByReference();
                PointerByReference leida = new PointerByReference();
                error = new PointerByReference();
                boolean ok = FP.fp_device_verify_sync(lector, huella, cancelar,
                        null, null, coincide, leida, error);
                if (leida.getValue() != null) {
                    publicarImagen(leida.getValue());
                    GOBJ.g_object_unref(leida.getValue());
                }
                if (!ok) {
                    // El primer campo de GError es el dominio del error
                    if (error.getValue().getInt(0) != FP.fp_device_retry_quark()) {
                        throw excepcion(error);
                    }
                    GLIB.g_error_free(error.getValue());
                    mensajes.accept("No se leyó bien");
                } else if (coincide.getValue() != 0) {
                    return true;
                } else {
                    mensajes.accept("No coincide");
                }
            }
            return false;
        } finally {
            liberar(reloj, cancelar);
            GOBJ.g_object_unref(huella);
        }
    }

    @Override
    public synchronized void close() {
        FP.fp_device_close_sync(lector, null, null);
        GOBJ.g_object_unref(contexto);
    }

    private ScheduledExecutorService limite(Pointer cancelar) {
        ScheduledExecutorService reloj = Executors.newSingleThreadScheduledExecutor();
        reloj.schedule(() -> GIO.g_cancellable_cancel(cancelar),
                segundosLimite, TimeUnit.SECONDS);
        return reloj;
    }

    private static void liberar(ScheduledExecutorService reloj, Pointer cancelar) {
        reloj.shutdown();
        reloj.shutdownNow();
        try {
            reloj.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        GOBJ.g_object_unref(cancelar);
    }

    private static byte[] serializar(Pointer huella) throws IOException {
        PointerByReference datos = new PointerByReference();
        NativeLongByReference largo = new NativeLongByReference();
        PointerByReference error = new PointerByReference();
        if (!FP.fp_print_serialize(huella, datos, largo, error)) throw excepcion(error);
        byte[] copia = datos.getValue().getByteArray(0, largo.getValue().intValue());
        GLIB.g_free(datos.getValue());
        return copia;
    }

    private static void guardar(Path destino, byte[] datos) throws IOException {
        Files.createDirectories(BASE, PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")));
        Files.deleteIfExists(destino);
        Files.createFile(destino, PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rw-------")));
        Files.write(destino, datos, StandardOpenOption.TRUNCATE_EXISTING);
    }

    private static Path ruta(String usuario) throws IOException {
        if (!usuario.matches("[A-Za-z0-9_-]{1,32}")) {
            throw new IOException("Nombre de usuario no válido");
        }
        return BASE.resolve(usuario + ".fp");
    }

    private static IOException excepcion(PointerByReference error) {
        Pointer e = error.getValue();
        if (e == null) return new IOException("Error desconocido de libfprint");
        // GError: dominio (int), código (int), mensaje (char*)
        String mensaje = e.getPointer(8).getString(0, "UTF-8");
        GLIB.g_error_free(e);
        return new IOException(mensaje);
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2 || !(args[0].equals("enrolar") || args[0].equals("login"))) {
            System.err.println("Uso: LectorHuellaNativo enrolar|login USUARIO");
            System.exit(1);
        }
        try (LectorHuellaNativo lector = new LectorHuellaNativo(60)) {
            if (args[0].equals("enrolar")) {
                lector.enrolar(args[1], System.out::println);
                System.out.println("Usuario enrolado");
            } else {
                boolean ok = lector.validar(args[1], System.out::println);
                System.out.println(ok ? "Acceso concedido" : "Acceso denegado");
            }
        }
    }
}