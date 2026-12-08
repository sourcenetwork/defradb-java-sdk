// Copyright 2026 Democratized Data Foundation
//
// Use of this software is governed by the Business Source License
// included in the file licenses/BSL.txt.
//
// As of the Change Date specified in that file, in accordance with
// the Business Source License, use of this software will be governed
// by the Apache License, Version 2.0, included in the file
// licenses/APL.txt.

package source.defra.proximity;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Reads a nearby phone's info characteristic: connect, raise the MTU so the
 * value fits one read, find the service, read, disconnect. Android's GATT
 * client handles one operation at a time, so the radio runs one read at a
 * time, on a thread of its own, which waits here with a deadline.
 */
@SuppressLint("MissingPermission")
final class GattInfoReader {

    private static final long DEADLINE_MS = 10_000;
    private static final int MTU = 64;

    private GattInfoReader() {
    }

    /** {@code device}'s info, or null when it could not be read in time or is not one this phone speaks. */
    static ProximityIds.Info read(Context context, BluetoothDevice device, UUID service) {
        CompletableFuture<byte[]> value = new CompletableFuture<>();
        BluetoothGattCallback callback = new BluetoothGattCallback() {
            @Override
            public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
                if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    value.complete(null);
                } else if (newState == BluetoothProfile.STATE_CONNECTED && !gatt.requestMtu(MTU)) {
                    discover(gatt);
                }
            }

            @Override
            public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {
                discover(gatt);
            }

            @Override
            public void onServicesDiscovered(BluetoothGatt gatt, int status) {
                BluetoothGattService found = gatt.getService(service);
                BluetoothGattCharacteristic info = found == null ? null
                        : found.getCharacteristic(ProximityIds.INFO_CHARACTERISTIC);
                if (status != BluetoothGatt.GATT_SUCCESS || info == null || !gatt.readCharacteristic(info)) {
                    value.complete(null);
                }
            }

            @Override
            public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic,
                    byte[] read, int status) {
                value.complete(status == BluetoothGatt.GATT_SUCCESS ? read : null);
            }

            // Before Android 13, the only form Android calls.
            @Override
            @SuppressWarnings("deprecation")
            public void onCharacteristicRead(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic,
                    int status) {
                value.complete(status == BluetoothGatt.GATT_SUCCESS ? characteristic.getValue() : null);
            }

            private void discover(BluetoothGatt gatt) {
                if (!gatt.discoverServices()) {
                    value.complete(null);
                }
            }
        };
        BluetoothGatt gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) {
            return null;
        }
        try {
            return ProximityIds.parse(value.get(DEADLINE_MS, TimeUnit.MILLISECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException | TimeoutException e) {
            return null;
        } finally {
            gatt.disconnect();
            gatt.close();
        }
    }
}
