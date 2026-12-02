variable "region" {
  description = "Region de AWS"
  type        = string
  default     = "eu-west-3"
}

variable "project" {
  description = "Prefijo para nombrar los recursos"
  type        = string
  default     = "incident-manager"
}

variable "image_tag" {
  description = "Etiqueta de la imagen en ECR que se despliega"
  type        = string
  default     = "v1"
}

variable "alert_email" {
  description = "Correo que recibe las alarmas"
  type        = string
}