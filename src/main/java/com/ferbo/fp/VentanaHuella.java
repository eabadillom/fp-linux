package com.ferbo.fp;
 
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Image;
import java.awt.image.BufferedImage;

import javax.swing.ImageIcon;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
 
/** Ventana que muestra cada lectura. Uso: VentanaHuella enrolar|login USUARIO */
public class VentanaHuella {
 
    public static void main(String[] args) {
        if (args.length != 2 || !(args[0].equals("enrolar") || args[0].equals("login"))) {
            System.err.println("Uso: VentanaHuella enrolar|login USUARIO");
            System.exit(1);
        }
        SwingUtilities.invokeLater(() -> abrir(args[0], args[1]));
    }
 
    private static void abrir(String accion, String usuario) {
        JLabel imagen = new JLabel("Esperando huella", SwingConstants.CENTER);
        imagen.setPreferredSize(new Dimension(400, 450));
        JLabel estado = new JLabel("Abriendo el lector...", SwingConstants.CENTER);
 
        JFrame ventana = new JFrame("Lector de huella");
        ventana.add(imagen, BorderLayout.CENTER);
        ventana.add(estado, BorderLayout.SOUTH);
        ventana.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        ventana.pack();
        ventana.setLocationRelativeTo(null);
        ventana.setVisible(true);
 
        // El lector bloquea: se usa desde un hilo aparte
        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() throws Exception {
                try (LectorHuellaNativo lector = new LectorHuellaNativo(60)) {
                    lector.setAlCapturar(foto -> SwingUtilities.invokeLater(() -> {
                        imagen.setText(null);
                        imagen.setIcon(new ImageIcon(ampliar(foto)));
                    }));
                    java.util.function.Consumer<String> mensajes =
                            m -> SwingUtilities.invokeLater(() -> estado.setText(m));
                    if (accion.equals("enrolar")) {
                        lector.enrolar(usuario, mensajes);
                        return "Usuario enrolado";
                    }
                    return lector.validar(usuario, mensajes)
                            ? "Acceso concedido" : "Acceso denegado";
                }
            }
 
            @Override
            protected void done() {
                try {
                    estado.setText(get());
                } catch (Exception e) {
                    estado.setText("Error: " + e.getMessage());
                }
            }
        }.execute();
    }
 
    private static Image ampliar(BufferedImage foto) {
        double escala = Math.min(400.0 / foto.getWidth(), 450.0 / foto.getHeight());
        return foto.getScaledInstance((int) (foto.getWidth() * escala),
                (int) (foto.getHeight() * escala), Image.SCALE_SMOOTH);
    }
}
 