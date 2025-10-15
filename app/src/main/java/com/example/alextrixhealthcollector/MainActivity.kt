package com.example.alextrixhealthcollector

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.lifecycle.lifecycleScope
import com.example.alextrixhealthcollector.ui.theme.AlextrixHealthCollectorTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.delay
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit

class MainActivity : AppCompatActivity() {
    
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var client: HealthConnectClient
    private val httpClient = OkHttpClient()
    
    // Permisos requeridos según documentación oficial
    private val PERMISSIONS = setOf(
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
        HealthPermission.getReadPermission(BodyTemperatureRecord::class)
    )
    
    // Estado para la UI
    private var isConnected by mutableStateOf(false)
    private var heartRate by mutableStateOf(0.0)
    private var spo2 by mutableStateOf(0.0)
    private var temperature by mutableStateOf(0.0)
    private var alerta by mutableStateOf("")
    private var status by mutableStateOf("Iniciando...")

    // Contract para solicitar permisos según documentación oficial Health Connect
    private val requestPermissionActivityContract = PermissionController.createRequestPermissionResultContract()
    private val requestPermissions = registerForActivityResult(requestPermissionActivityContract) { grantedPermissions ->
        Log.d("HealthConnect", "Callback de permisos recibido: $grantedPermissions")
        Log.d("HealthConnect", "Permisos requeridos: $PERMISSIONS")
        
        lifecycleScope.launch {
            try {
                // Usar directamente el resultado del callback según documentación oficial
                val allPermissionsGranted = grantedPermissions.containsAll(PERMISSIONS)
                Log.d("HealthConnect", "Todos los permisos concedidos: $allPermissionsGranted")
                
                // Verificar también el estado actual como respaldo
                delay(300) // Dar tiempo adicional para que se procese
                val currentGranted = try {
                    client.permissionController.getGrantedPermissions()
                } catch (e: Exception) {
                    Log.e("HealthConnect", "Error obteniendo permisos actuales", e)
                    grantedPermissions
                }
                
                Log.d("HealthConnect", "Permisos actuales del sistema: $currentGranted")
                
                // Usar ambos criterios para mayor precisión
                val permissionsOk = allPermissionsGranted || currentGranted.containsAll(PERMISSIONS)
                
                if (permissionsOk) {
                    runOnUiThread {
                        status = "Permisos concedidos, iniciando recolección..."
                        isConnected = true
                    }
                    iniciarRecoleccion()
                } else {
                    runOnUiThread {
                        status = "Permisos no concedidos. Presiona el botón nuevamente."
                        isConnected = false
                    }
                }
            } catch (e: Exception) {
                Log.e("HealthConnect", "Error en callback de permisos", e)
                runOnUiThread {
                    status = "Error procesando permisos: ${e.message}"
                    isConnected = false
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        
        // Verificar disponibilidad de Health Connect según documentación oficial
        val providerPackageName = "com.google.android.apps.healthdata"
        val availabilityStatus = HealthConnectClient.getSdkStatus(this, providerPackageName)
        
        when (availabilityStatus) {
            HealthConnectClient.SDK_UNAVAILABLE -> {
                runOnUiThread {
                    status = "Health Connect no está disponible"
                }
                return
            }
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> {
                // Redirigir a Play Store para actualizar Health Connect
                try {
                    val uriString = "market://details?id=$providerPackageName&url=healthconnect%3A%2F%2Fonboarding"
                    startActivity(
                        Intent(Intent.ACTION_VIEW).apply {
                            setPackage("com.android.vending")
                            data = Uri.parse(uriString)
                            putExtra("overlay", true)
                            putExtra("callerId", packageName)
                        }
                    )
                } catch (e: Exception) {
                    Log.e("HealthConnect", "Error abriendo Play Store", e)
                }
                return
            }
            HealthConnectClient.SDK_AVAILABLE -> {
                // Health Connect está disponible, continuar
            }
        }
        
        try {
            client = HealthConnectClient.getOrCreate(this)
            lifecycleScope.launch {
                checkPermissionsAndRun()
            }
        } catch (e: Exception) {
            Log.e("HealthConnect", "Error inicializando Health Connect", e)
            status = "Error: Health Connect no disponible"
        }
        
        setContent {
            AlextrixHealthCollectorTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    MainScreen(
                        modifier = Modifier.padding(innerPadding),
                        isConnected = isConnected,
                        heartRate = heartRate,
                        spo2 = spo2,
                        temperature = temperature,
                        alerta = alerta,
                        status = status,
                        onOpenHealthConnect = { abrirHealthConnect() }
                    )
                }
            }
        }
    }

    // Método para abrir Health Connect manualmente según documentación oficial
    private fun abrirHealthConnect() {
        runOnUiThread {
            try {
                Log.d("HealthConnect", "Solicitando permisos desde botón...")
                status = "Solicitando permisos de Health Connect..."
                
                // Usar el método oficial según documentación del codelab
                requestPermissions.launch(PERMISSIONS)
                
            } catch (e: Exception) {
                Log.e("HealthConnect", "Error lanzando solicitud de permisos desde botón", e)
                status = "Error al solicitar permisos. Verifica que Health Connect esté instalado."
                
                // Fallback: intentar abrir Health Connect directamente
                try {
                    val launchIntent = packageManager.getLaunchIntentForPackage("com.google.android.apps.healthdata")
                    if (launchIntent != null) {
                        startActivity(launchIntent)
                        status = "Abriendo Health Connect manualmente..."
                    } else {
                        status = "Health Connect no encontrado. Instálalo desde Play Store"
                    }
                } catch (e2: Exception) {
                    Log.e("HealthConnect", "Error abriendo Health Connect como fallback", e2)
                    status = "Error: No se puede abrir Health Connect"
                }
            }
        }
    }

    // Método mejorado para verificación de permisos según documentación oficial
    private suspend fun checkPermissionsAndRun() {
        try {
            val granted = client.permissionController.getGrantedPermissions()
            Log.d("HealthConnect", "Verificando permisos iniciales...")
            Log.d("HealthConnect", "Permisos concedidos: $granted")
            Log.d("HealthConnect", "Permisos requeridos: $PERMISSIONS")
            
            val missingPermissions = PERMISSIONS - granted
            Log.d("HealthConnect", "Permisos faltantes: $missingPermissions")
            
            if (granted.containsAll(PERMISSIONS)) {
                // Permisos ya concedidos; proceder con la recolección de datos
                Log.d("HealthConnect", "Todos los permisos están concedidos")
                runOnUiThread {
                    status = "Permisos concedidos, iniciando recolección..."
                    isConnected = true
                }
                iniciarRecoleccion()
            } else {
                // Mostrar información detallada sobre permisos faltantes
                Log.d("HealthConnect", "Faltan permisos: $missingPermissions")
                runOnUiThread {
                    if (granted.isNotEmpty()) {
                        status = "Concedidos ${granted.size}/${PERMISSIONS.size} permisos. Presiona el botón para los restantes."
                    } else {
                        status = "Presiona 'Abrir Health Connect' para conceder permisos"
                    }
                    isConnected = false
                }
            }
        } catch (e: Exception) {
            Log.e("HealthConnect", "Error verificando permisos iniciales", e)
            runOnUiThread {
                status = "Error verificando permisos: ${e.message}"
                isConnected = false
            }
        }
    }

    private fun iniciarRecoleccion() {
        runOnUiThread {
            isConnected = true
            status = "Recolectando datos cada 10 segundos..."
        }
        
        scope.launch {
            while (isActive && isConnected) {
                try {
                    val bpm = leerHeartRate()
                    val spo2Value = leerSpO2()
                    val tempValue = leerTemp()
                    
                    if (bpm != null && spo2Value != null && tempValue != null) {
                        val alertaValue = evaluarAlertas(bpm, spo2Value, tempValue)
                        
                        runOnUiThread {
                            heartRate = bpm
                            spo2 = spo2Value
                            temperature = tempValue
                            alerta = alertaValue
                        }
                        enviarServidor(bpm, spo2Value, tempValue, alertaValue)
                    }
                } catch (e: Exception) {
                    Log.e("HealthConnect", "Error leyendo datos", e)
                    runOnUiThread {
                        status = "Error leyendo datos: ${e.message}"
                    }
                }
                
                delay(10000) // cada 10 segundos según especificación
            }
        }
    }

    private suspend fun leerHeartRate(): Double? {
        return try {
            val response = client.readRecords(
                ReadRecordsRequest(
                    HeartRateRecord::class,
                    timeRangeFilter = TimeRangeFilter.after(Instant.now().minus(2, ChronoUnit.MINUTES))
                )
            )
            response.records.lastOrNull()?.samples?.lastOrNull()?.beatsPerMinute?.toDouble()
        } catch (e: Exception) {
            Log.e("HealthConnect", "Error leyendo frecuencia cardíaca", e)
            null
        }
    }

    private suspend fun leerSpO2(): Double? {
        return try {
            val response = client.readRecords(
                ReadRecordsRequest(
                    OxygenSaturationRecord::class,
                    timeRangeFilter = TimeRangeFilter.after(Instant.now().minus(2, ChronoUnit.MINUTES))
                )
            )
            response.records.lastOrNull()?.percentage?.let { percentage ->
                percentage.value.toDouble()
            }
        } catch (e: Exception) {
            Log.e("HealthConnect", "Error leyendo SpO2", e)
            null
        }
    }

    private suspend fun leerTemp(): Double? {
        return try {
            val response = client.readRecords(
                ReadRecordsRequest(
                    BodyTemperatureRecord::class,
                    timeRangeFilter = TimeRangeFilter.after(Instant.now().minus(5, ChronoUnit.MINUTES))
                )
            )
            response.records.lastOrNull()?.temperature?.let { temp ->
                // Acceso correcto al valor de temperatura en grados Celsius
                temp.inCelsius.toDouble()
            } ?: 36.5 // Valor por defecto si no hay registros
        } catch (e: Exception) {
            Log.e("HealthConnect", "Error leyendo temperatura", e)
            36.5 // valor por defecto en caso de error
        }
    }

    // Función para evaluar alertas según los umbrales definidos
    private fun evaluarAlertas(bpm: Double, spo2: Double, temp: Double): String {
        return when {
            bpm > 120 -> "⚠️ Frecuencia cardíaca alta (>120 lpm)"
            spo2 < 90 -> "❗ Oxigenación baja (<90%)"
            temp > 38 -> "🔥 Temperatura elevada (>38 °C)"
            bpm in 60.0..100.0 && spo2 in 95.0..100.0 && temp in 36.5..37.5 ->
                "🟢 Valores normales"
            else -> "🟡 En observación"
        }
    }

    private fun enviarServidor(bpm: Double, spo2: Double, temp: Double, alerta: String) {
        val json = """
        {
          "idUsuario": "ALEX-01",
          "frecuenciaCardiaca": $bpm,
          "spo2": $spo2,
          "skinTemp": $temp,
          "alerta": "$alerta",
          "gps": {"lat": -16.3989, "lon": -71.537},
          "timestamp": "${System.currentTimeMillis()}"
        }
        """.trimIndent()
        
        val request = Request.Builder()
            .url("http://192.168.1.10:8000/api/sensores") // Cambia esta IP por la de tu servidor
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()

        httpClient.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.e("HTTP", "Error enviando datos", e)
                runOnUiThread {
                    status = "Error enviando datos al servidor"
                }
            }

            override fun onResponse(call: Call, response: Response) {
                val body = response.body?.string()
                Log.d("HTTP", "Respuesta del servidor: $body")
                runOnUiThread {
                    status = "Datos enviados - ${Instant.now().toString().substring(11, 19)}"
                }
                response.close()
            }
        })
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        httpClient.dispatcher.executorService.shutdown()
    }
}

@Composable
fun MainScreen(
    modifier: Modifier = Modifier,
    isConnected: Boolean,
    heartRate: Double,
    spo2: Double,
    temperature: Double,
    alerta: String,
    status: String,
    onOpenHealthConnect: () -> Unit = {}
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "ALEXTRIX Health Collector",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 32.dp)
        )
        
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (isConnected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.errorContainer
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (isConnected) "Conectado" else "Desconectado",
                    fontWeight = FontWeight.Bold,
                    color = if (isConnected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error
                )
                
                Text(
                    text = status,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
        
        // Botón para abrir Health Connect cuando no está conectado
        if (!isConnected) {
            Button(
                onClick = onOpenHealthConnect,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary
                )
            ) {
                Text(
                    text = "Abrir Health Connect",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        
        if (isConnected) {
            // Primera fila: Frecuencia cardíaca y SpO₂
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Card(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("F. Cardiaca", fontSize = 14.sp)
                        Text(
                            text = "${heartRate.toInt()} BPM",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                
                Card(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("SpO₂", fontSize = 14.sp)
                        Text(
                            text = "${spo2.toInt()}%",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }
            
            // Segunda fila: Temperatura
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Temperatura", fontSize = 14.sp)
                    Text(
                        text = String.format("%.1f °C", temperature),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
            
            // Tercera fila: Alerta
            if (alerta.isNotEmpty()) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = when {
                            alerta.contains("⚠️") || alerta.contains("❗") || alerta.contains("🔥") -> 
                                MaterialTheme.colorScheme.errorContainer
                            alerta.contains("🟢") -> 
                                MaterialTheme.colorScheme.primaryContainer
                            else -> 
                                MaterialTheme.colorScheme.secondaryContainer
                        }
                    )
                ) {
                    Text(
                        text = alerta,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(16.dp),
                        color = when {
                            alerta.contains("⚠️") || alerta.contains("❗") || alerta.contains("🔥") -> 
                                MaterialTheme.colorScheme.onErrorContainer
                            alerta.contains("🟢") -> 
                                MaterialTheme.colorScheme.onPrimaryContainer
                            else -> 
                                MaterialTheme.colorScheme.onSecondaryContainer
                        }
                    )
                }
            }
        }
    }
}