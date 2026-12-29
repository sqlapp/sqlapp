# sqlapp logo

The selected logo is [`sqlapp-logo-dark.png`](sqlapp-logo-dark.png).
It combines a teal database and connected table symbol with a white `sqlapp`
wordmark on a dark navy background.

This is a raster PNG with an opaque background, created using the built-in image
generation tool. It is not a transparent image or an editable vector master.

Generation brief: a clean horizontal logo with a compact teal database cylinder
connected to two table symbols, a large white lowercase geometric sans-serif
`sqlapp` wordmark, and a dark navy background, with generous margins.

## Application icon

[`sqlapp-desktop-icon.svg`](sqlapp-desktop-icon.svg) is the icon of sqlapp Desktop: the
symbol of the logo, redrawn as shapes on a square. Sizes up to 32 pixels use a simpler
symbol, because the table cells would blur.

[`GenerateIcons.java`](GenerateIcons.java) is the source of every format. After a
change, run it with Java 25 from the repository root and commit the results:

```shell
java design/logo/GenerateIcons.java
```

It writes the SVG, the window icons in `sqlapp-swing/src/main/resources` and the
Windows, macOS and Linux package icons in `sqlapp-swing/gradle/icons`.
