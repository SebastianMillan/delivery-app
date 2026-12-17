package com.deliverysl.luxurydelivery.restaurant.model;

import com.deliverysl.luxurydelivery.category.model.Category;
import com.deliverysl.luxurydelivery.utils.ActivableEntity;
import com.deliverysl.luxurydelivery.user.model.Employee;
import com.deliverysl.luxurydelivery.type.model.Type;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.DynamicUpdate;

import java.util.ArrayList;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@DynamicUpdate
@Entity
public class Restaurant extends ActivableEntity {

    @Id
    @GeneratedValue(
            strategy = GenerationType.IDENTITY
    )
    private Long id;

    /*@Column(unique = true)*/
    private String name;

    private String avatar;
    private String location;
    private double rating;
    private String description;
    private String phone;

    @Embedded
    private RestaurantDelivery delivery;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "type_id")
    private Type type;

    @OneToMany(
            mappedBy = "restaurant",
            cascade = CascadeType.ALL,//Elimina todos los empleados que pertenezcan al restaurante si este se borra
            orphanRemoval = true
    )
    private List<Employee> employeeList;
    @OneToMany(
            mappedBy = "restaurant",
            cascade = CascadeType.ALL,
            orphanRemoval = true
    )
    private List<Category> categoryList;

    public void addCategory(Category category){
        this.categoryList.add(category);
        category.setRestaurant(this);
    }

    /*public void deleteCategory(Category category){
        this.categoryList.remove(category);
        category.setRestaurant(null);
    }*/

    public void setDefaultType(Type defaultType){
        this.type = defaultType;
        defaultType.getRestaurantList().add(this);
    }

}
