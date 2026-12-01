package ro.tracker;

public class Distanta {

    // Distanța în metri între două puncte (latitudine, longitudine în grade).
    public static double metri(double lat1, double lon1, double lat2, double lon2) {
        double raza = 6371000;   // raza Pământului, în metri

        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);

        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);

        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return raza * c;
    }
}
