package demo;

import java.util.List;
import org.springframework.cache.annotation.*;
import org.springframework.data.repository.CrudRepository;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

@RestController
public class Main {
    record Country(long id) {}

    record City(long id) {}

    record Planet(long id) {}

    interface Countries extends CrudRepository<Country, Long> {}

    interface Cities extends CrudRepository<City, Long> {}

    interface Planets extends CrudRepository<Planet, Long> {}

    @Service
    static class Places {
        private final Countries countries;
        private final Cities cities;
        private final Planets planets;

        Places(Countries countries, Cities cities, Planets planets) {
            this.countries = countries;
            this.cities = cities;
            this.planets = planets;
        }

        @Cacheable("countries")
        public List<Country> countries() { // bad
            return countries.findAll();
        }

        @Cacheable("cities")
        public List<City> cities() {
            return cities.findAll();
        }

        /** Nothing changes them. */
        @Cacheable("planets")
        public List<Planet> planets() {
            return planets.findAll();
        }

        public void add(Country country) {
            countries.save(country);
        }

        @CacheEvict(value = "cities", allEntries = true)
        public void add(City city) {
            cities.save(city);
        }
    }

    private final Places places;

    Main(Places places) {
        this.places = places;
    }

    @PostMapping("/countries")
    public void add(@RequestBody Country country) {
        places.add(country);
    }

    @PostMapping("/cities")
    public void add(@RequestBody City city) {
        places.add(city);
    }

    @GetMapping("/all")
    public String all() {
        return places.countries() + "" + places.cities() + places.planets();
    }
}
