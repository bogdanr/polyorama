# When a projector stops at the maker's logo

This can happen if the power was cut while Setup was changing the boot image, or if the changed image does not suit that projector. Setup saves the original image first, in the folder `polyorama-recovery` on the USB stick that was in the projector.

You need that folder and a USB stick formatted as FAT32.

1. On a computer, open `polyorama-recovery` and copy the folders in it (`update`, and `scripts` if there is one) to the **top** of the stick, so that the stick has `update/auto_update.txt`.
2. Unplug the projector, put the stick in, and plug the power back in. Press the power button if it does not start by itself. It writes the original image back and starts, about ten seconds slower than usual. The HY300 and HY350 show no progress bar.
3. When Android is up, take the stick out and delete those folders from its top. While they are there, every start with that stick writes the image again.

The projector is then as it was before Setup rooted it, with Polyorama still installed. The file `HOW-TO-RECOVER.txt` in the folder says the same, with the checksum of the image.

## Good to know

- **Use only the folder made by the same projector.** An image from another one, even of the same model, can carry another firmware.
- **Where it was proven.** Putting an image back this way was tested on an HY300, an HY350 and an HY350 Max. On the one HY450 Max that ever needed it, after a fault in an early version of Setup that has since been fixed, the stick did not help, and the projector had to be written again over a USB cable from a computer.
- **No stick was in the projector during Setup?** Then the image was saved only inside the projector, and running Setup again does not make a new one. While the projector still works, leave Setup installed and copy the image out with `adb pull /data/local/tmp` (the file ends in `.stock.img`).
- **It still stops at the logo?** [Open an issue](https://github.com/bogdanr/polyorama/issues) with the model, and a photo of the label underneath with the serial number covered.
