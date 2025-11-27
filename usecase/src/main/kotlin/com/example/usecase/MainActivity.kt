package com.example.usecase

import android.Manifest
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.tomtom.sdk.datamanagement.navigationtile.NavigationTileStore
import com.tomtom.sdk.datamanagement.navigationtile.NavigationTileStoreConfiguration
import com.tomtom.sdk.location.DefaultLocationProviderFactory
import com.tomtom.sdk.location.GeoLocation
import com.tomtom.sdk.location.GeoPoint
import com.tomtom.sdk.location.LocationProvider
import com.tomtom.sdk.location.LocationProviderConfig
import com.tomtom.sdk.location.OnLocationUpdateListener
import com.tomtom.sdk.location.mapmatched.MapMatchedLocationProviderFactory
import com.tomtom.sdk.map.display.MapOptions
import com.tomtom.sdk.map.display.TomTomMap
import com.tomtom.sdk.map.display.camera.CameraTrackingMode
import com.tomtom.sdk.map.display.common.screen.Padding
import com.tomtom.sdk.map.display.location.LocationMarkerOptions
import com.tomtom.sdk.map.display.route.Instruction
import com.tomtom.sdk.map.display.route.RouteOptions
import com.tomtom.sdk.map.display.ui.MapFragment
import com.tomtom.sdk.navigation.RoutePlan
import com.tomtom.sdk.navigation.TomTomNavigation
import com.tomtom.sdk.navigation.online.Configuration
import com.tomtom.sdk.navigation.online.OnlineTomTomNavigationFactory
import com.tomtom.sdk.navigation.ui.NavigationFragment
import com.tomtom.sdk.navigation.ui.NavigationUiOptions
import com.tomtom.sdk.routing.RoutePlanner
import com.tomtom.sdk.routing.RoutePlanningCallback
import com.tomtom.sdk.routing.RoutePlanningResponse
import com.tomtom.sdk.routing.RoutingFailure
import com.tomtom.sdk.routing.options.Itinerary
import com.tomtom.sdk.routing.options.RoutePlanningOptions
import com.tomtom.sdk.routing.online.OnlineRoutePlanner
import com.tomtom.sdk.routing.route.Route
import kotlinx.coroutines.Dispatchers
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var mapFragment: MapFragment
    private lateinit var tomTomMap: TomTomMap

    private lateinit var locationProvider: LocationProvider
    private lateinit var mapMatchedProvider: LocationProvider
    private val navigationTileStore: NavigationTileStore by lazy {
        NavigationTileStore.create(
            applicationContext,
            NavigationTileStoreConfiguration(BuildConfig.TOMTOM_API_KEY)
        )
    }
    private lateinit var routePlanner: RoutePlanner
    private lateinit var tomTomNavigation: TomTomNavigation
    private lateinit var navigationFragment: NavigationFragment
    private lateinit var routePlanningOptions: RoutePlanningOptions
    private var route: Route? = null
    private var lastKnownLocation: GeoPoint? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initRouting()
        requestLocationPermissions()
        initMap()
    }

    // ---------------------------- MAP INITIALIZATION ---------------------------- //
    private fun initMap() {
        mapFragment = MapFragment.newInstance(MapOptions(mapKey = BuildConfig.TOMTOM_API_KEY))

        supportFragmentManager.beginTransaction()
            .replace(R.id.map_fragment_container, mapFragment)
            .commitNow()

        mapFragment.getMapAsync { map ->
            tomTomMap = map

            if (areLocationPermissionsGranted()) {
                initLocationProvider()
                initNavigation()
                initMapMatchedProvider()
                showUserLocation()
            }

            tomTomMap.addMapLongClickListener { geoPoint ->
                clearMap()
                planRouteTo(geoPoint)
                true
            }
        }
    }

    private fun getLastKnownGeoPoint(): GeoPoint? {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val hasFineLocation = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarseLocation = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFineLocation && !hasCoarseLocation) return null

        return try {
            val lastLocation = when {
                hasFineLocation -> {
                    lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                        ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                }
                hasCoarseLocation -> lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                else -> null
            }
            lastLocation?.let { GeoPoint(it.latitude, it.longitude) }
        } catch (e: SecurityException) {
            e.printStackTrace()
            null
        }
    }

    // ---------------------------- LOCATION PROVIDER ---------------------------- //
    private fun initLocationProvider() {
        locationProvider = DefaultLocationProviderFactory.create(
            applicationContext,
            Dispatchers.Default,
            LocationProviderConfig()
        )

        if (areLocationPermissionsGranted()) {
            lastKnownLocation = getLastKnownGeoPoint()
        }

        locationProvider.addOnLocationUpdateListener { location ->
            lastKnownLocation = GeoPoint(location.position.latitude, location.position.longitude)
            runOnUiThread {
                if (!::tomTomMap.isInitialized) return@runOnUiThread
                // Only set circular pointer for normal location display
                if (!::mapMatchedProvider.isInitialized) {
                    tomTomMap.setLocationProvider(locationProvider)
                    tomTomMap.enableLocationMarker(
                        LocationMarkerOptions(LocationMarkerOptions.Type.Pointer)
                    )
                }
            }
        }

        locationProvider.enable()
    }

    private fun initMapMatchedProvider() {
        tomTomNavigation = OnlineTomTomNavigationFactory.create(
            Configuration(
                context = applicationContext,
                navigationTileStore = navigationTileStore,
                locationProvider = locationProvider,
                routePlanner = routePlanner
            )
        )
        // Create map-matched provider only once
        mapMatchedProvider = MapMatchedLocationProviderFactory.create(tomTomNavigation)
    }

    // ---------------------------- LOCATION PERMISSIONS ---------------------------- //
    private fun requestLocationPermissions() {
        if (!areLocationPermissionsGranted()) {
            locationPermissionRequest.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
        } else {
            initLocationProvider()
            initNavigation()
            initMapMatchedProvider()
        }
    }

    private val locationPermissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            initLocationProvider()
            initNavigation()
            initMapMatchedProvider()
        } else {
            Toast.makeText(this, "Location permission required", Toast.LENGTH_LONG).show()
        }
    }

    private fun areLocationPermissionsGranted(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

    // ---------------------------- ROUTING ---------------------------- //
    private fun initRouting() {
        routePlanner =
            OnlineRoutePlanner.create(context = this, apiKey = BuildConfig.TOMTOM_API_KEY)
    }

    private fun initNavigation() {
        tomTomNavigation = OnlineTomTomNavigationFactory.create(
            Configuration(
                context = applicationContext,
                navigationTileStore = navigationTileStore,
                locationProvider = locationProvider,
                routePlanner = routePlanner
            )
        )
        tomTomNavigation.preferredLanguage = Locale.US
    }

    private fun showUserLocation() {
        if (!::tomTomMap.isInitialized) return

        locationProvider.addOnLocationUpdateListener(object : OnLocationUpdateListener {
            var enabledOnce = false
            override fun onLocationUpdate(location: GeoLocation) {
                if (!enabledOnce) {
                    runOnUiThread {
                        tomTomMap.setLocationProvider(locationProvider)
                        tomTomMap.enableLocationMarker(
                            LocationMarkerOptions(LocationMarkerOptions.Type.Pointer)
                        )
                    }
                    enabledOnce = true
                }
            }
        })

        locationProvider.enable()
    }

    private fun planRouteTo(destination: GeoPoint) {
        val origin = lastKnownLocation ?: run {
            Toast.makeText(this, "Waiting for GPS...", Toast.LENGTH_SHORT).show()
            return
        }

        val itinerary = Itinerary(origin = origin, destination = destination)
        routePlanningOptions = RoutePlanningOptions(itinerary)

        routePlanner.planRoute(routePlanningOptions, object : RoutePlanningCallback {
            override fun onSuccess(result: RoutePlanningResponse) {
                route = result.routes.firstOrNull()
                route?.let { r ->
                    runOnUiThread {
                        drawRoute(r)
                        startNavigation(r)
                    }
                }
            }

            override fun onFailure(failure: RoutingFailure) {
                Toast.makeText(
                    this@MainActivity,
                    "Route planning failed: ${failure.message}",
                    Toast.LENGTH_SHORT
                ).show()
            }

            override fun onRoutePlanned(route: Route) {}
        })
    }

    private fun drawRoute(route: Route) {
        val instructions =
            route.legs.flatMap { it.instructions }.map { Instruction(it.routeOffset) }
        val options = RouteOptions(
            geometry = route.geometry,
            instructions = instructions,
            routeOffset = route.routePoints.map { it.routeOffset },
            destinationMarkerVisible = true,
            departureMarkerVisible = true,
            tag = route.id.toString()
        )
        tomTomMap.addRoute(options)
        tomTomMap.zoomToRoutes(100)
    }

    private fun startNavigation(route: Route) {
        initNavigationFragment()
        navigationFragment.setTomTomNavigation(tomTomNavigation)

        // Initialize and enable map-matched provider
        mapMatchedProvider = MapMatchedLocationProviderFactory.create(tomTomNavigation)
        mapMatchedProvider.enable()

        // Set the map to use map-matched provider and Chevron marker
        tomTomMap.setLocationProvider(mapMatchedProvider)
        tomTomMap.enableLocationMarker(
            LocationMarkerOptions(LocationMarkerOptions.Type.Chevron)
        )
        tomTomMap.cameraTrackingMode = CameraTrackingMode.FollowRouteDirection

        // Start navigation
        navigationFragment.startNavigation(RoutePlan(route, routePlanningOptions))
        // (Removed stray <name>)
    }

    private fun initNavigationFragment() {
        if (!::navigationFragment.isInitialized) {
            navigationFragment =
                NavigationFragment.newInstance(NavigationUiOptions(keepInBackground = true))
        }
        supportFragmentManager.beginTransaction()
            .add(R.id.navigation_fragment_container, navigationFragment)
            .commitNow()
    }

    private val navigationListener = object : NavigationFragment.NavigationListener {
        override fun onStarted() {
            // Camera follows route and Chevron marker
            runOnUiThread {
                mapMatchedProvider.enable()
                tomTomMap.setLocationProvider(mapMatchedProvider)
                tomTomMap.enableLocationMarker(
                    LocationMarkerOptions(LocationMarkerOptions.Type.Chevron)
                )
                tomTomMap.cameraTrackingMode = CameraTrackingMode.FollowRouteDirection
            }
            setNavigationPadding()
        }

        override fun onStopped() {
            stopNavigation()
        }
    }

    private fun setNavigationPadding() {
        val padding = resources.getDimensionPixelOffset(R.dimen.map_padding_bottom)
        tomTomMap.setPadding(Padding(0, 0, 0, padding))
    }

    private fun stopNavigation() {
        navigationFragment.stopNavigation()
        tomTomMap.cameraTrackingMode = CameraTrackingMode.None
        tomTomMap.enableLocationMarker(LocationMarkerOptions(LocationMarkerOptions.Type.Pointer))
        tomTomMap.setPadding(Padding(0, 0, 0, 0))
        navigationFragment.removeNavigationListener(navigationListener)
        clearMap()
        initLocationProvider()
    }

    private fun clearMap() = tomTomMap.clear()
}
