output "alb_url" {
  description = "Direccion publica de la API"
  value       = "http://${aws_lb.main.dns_name}"
}