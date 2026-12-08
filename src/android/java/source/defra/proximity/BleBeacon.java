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
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.os.ParcelUuid;

import java.util.Arrays;
import java.util.UUID;

/**
 * What makes this phone visible: an advertisement under the network's
 * service UUID with the current token in its scan response, and a GATT
 * server whose one characteristic tells a scanner the node ID and PSM.
 * Called on the radio's event thread only.
 */
@SuppressLint("MissingPermission")
final class BleBeacon {

    /** Reports an advertising failure, by Android's AdvertiseCallback error code. */
    interface Failure {
        void advertisingFailed(int errorCode);
    }

    private final Context context;
    private final BluetoothManager manager;
    private final UUID service;
    private final Failure failure;
    private BluetoothGattServer server;
    private BluetoothLeAdvertiser advertiser;
    private byte[] info;
    private byte[] advertisedToken;

    private final AdvertiseCallback advertising = new AdvertiseCallback() {
        @Override
        public void onStartFailure(int errorCode) {
            failure.advertisingFailed(errorCode);
        }
    };

    BleBeacon(Context context, BluetoothManager manager, UUID service, Failure failure) {
        this.context = context;
        this.manager = manager;
        this.service = service;
        this.failure = failure;
    }

    /** Starts the GATT server answering with {@code info}, and advertising {@code token}. */
    void start(byte[] info, byte[] token) {
        this.info = info;
        server = manager.openGattServer(context, new BluetoothGattServerCallback() {
            @Override
            public void onCharacteristicReadRequest(BluetoothDevice device, int requestId, int offset,
                    BluetoothGattCharacteristic characteristic) {
                answer(device, requestId, offset, characteristic);
            }
        });
        if (server == null) {
            throw new IllegalStateException("Bluetooth refused a GATT server");
        }
        BluetoothGattService gatt = new BluetoothGattService(service, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        gatt.addCharacteristic(new BluetoothGattCharacteristic(ProximityIds.INFO_CHARACTERISTIC,
                BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ));
        server.addService(gatt);
        advertise(token);
    }

    /** Advertises {@code token}, restarting the advertisement when it changed. */
    void advertise(byte[] token) {
        if (Arrays.equals(token, advertisedToken)) {
            return;
        }
        BluetoothAdapter adapter = manager.getAdapter();
        if (advertiser == null) {
            advertiser = adapter.getBluetoothLeAdvertiser();
            if (advertiser == null) {
                throw new IllegalStateException("this phone cannot advertise over Bluetooth LE");
            }
        } else {
            advertiser.stopAdvertising(advertising);
        }
        ParcelUuid uuid = new ParcelUuid(service);
        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(true)
                .build();
        AdvertiseData data = new AdvertiseData.Builder().addServiceUuid(uuid).build();
        AdvertiseData response = new AdvertiseData.Builder().addServiceData(uuid, token).build();
        advertiser.startAdvertising(settings, data, response, advertising);
        advertisedToken = token;
    }

    /** Stops advertising and the GATT server. */
    void stop() {
        if (advertiser != null) {
            try {
                advertiser.stopAdvertising(advertising);
            } catch (RuntimeException e) {
                // Bluetooth went off under it.
            }
            advertiser = null;
        }
        advertisedToken = null;
        if (server != null) {
            server.close();
            server = null;
        }
    }

    private void answer(BluetoothDevice device, int requestId, int offset, BluetoothGattCharacteristic characteristic) {
        BluetoothGattServer server = this.server;
        if (server == null) {
            return;
        }
        byte[] value = info;
        if (!ProximityIds.INFO_CHARACTERISTIC.equals(characteristic.getUuid()) || value == null) {
            server.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null);
        } else if (offset > value.length) {
            server.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null);
        } else {
            server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset,
                    Arrays.copyOfRange(value, offset, value.length));
        }
    }
}
